package wm.damage.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import wm.damage.core.comp.CachedText
import wm.damage.core.geom.Geometry
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.local.BoundList
import wm.damage.core.local.Taps
import wm.damage.core.motion.ScrollEffect
import wm.damage.core.shell.DamageWindow
import wm.damage.core.shell.ListModel
import wm.damage.core.shell.ListBinding
import wm.damage.core.shell.ListStaging
import wm.damage.core.shell.WindowListCheck
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellSettings
import wm.damage.core.shell.WindowView
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg

/**
 * K1-2 stage 3a (the K1-2 spec §5, §6, §8 pins 1–7 and 11–14; decisions CK A8, CV): a window's list bound on the glasses
 * as glasses list 1 (entries 3–5, slot 0) by the real shell, end to end in the firmware model. Context for the reader:
 * Adam's own glasses on his own firmware fork; nothing here contacts a device — the glasses are the firmware model behind
 * [StartRig] on a bit-11 build (DamageCaps 0xdff) at the ladder's stage 5 on a 256 KiB session, its engine woken every
 * 4 ms. Every gesture is fired through the input hook on both lenses, then its stock message reaches the shell through the
 * transport after the 115 (§6.1, P2), as `MainLocalShellTest` does for Main.
 */
class WindowListShellTest {
    private companion object {
        val ROW_NAMES = listOf("Font", "Depth", "Notify", "Height", "Sort", "Refresh", "Preview", "Quiet", "Wrap", "Autoplay", "Shuffle", "Repeat")
        /** His app categories and their rows in all (`K1-2-spec.md` §3, counted on his phone): style rows plus the app's own. */
        val HIS_APPS = listOf("Reader" to 9, "Tmux" to 9, "Files" to 6, "Torrents" to 9, "Music" to 35, "Games" to 13, "Feed" to 16, "Bastion" to 3)
    }

    /** A window in Main's list (its own view a list of [n] rows, each row drawn as marks of its own, when [list]). */
    internal class Win(id: String, name: String, @Volatile var n: Int = 0, val list: Boolean = false) : DamageWindow(id, name, IconKind.FILES) {
        @Volatile var heavy = false
        /** K1-2 stage 4a: rows 10 to 19 drawn as noise in runs of two pixels across their whole rect (the strip's run-length
         *  form then costs about a byte per two pixels; a run of one pixel everywhere is a strip row the segment padding
         *  cannot pad — see the stage's report) — rows never on screen with the cursor near the top, so the phone's own frame
         *  stays light while the strip passes the space below the wheel's block: refused for its space. */
        @Volatile var ink = false
        /** K1-2 stage 4i: these rows drawn as noise in runs of ONE pixel across their whole rect (neighbours always differ:
         *  the level's parity follows x + y), from the rect's corner as a real row's paint is — so a row painted where the
         *  phone shows it draws what its row form drew — strip rows the segment padding cannot pad. */
        @Volatile var ink1: IntRange = IntRange.EMPTY
        /** Its own rows in its Settings category (beside the shell's style rows), each an On/Off row of a real-looking name. */
        @Volatile var appRows = 0
        override fun appSettings(): List<wm.damage.core.shell.HostSetting> = List(appRows) { i ->
            wm.damage.core.shell.HostSetting(ROW_NAMES[i % ROW_NAMES.size] + (if (i >= ROW_NAMES.size) " ${i / ROW_NAMES.size + 1}" else ""),
                listOf("On", "Off"), { if (i % 2 == 0) "On" else "Off" }, {})
        }
        val model = ListModel()
        /** K1-2 stage 3b: its own height (null: Global's); what row i draws — row [order]`[i]`'s marks (a reorder). */
        @Volatile var height: Int? = null
        override val preferredHeight: Int? get() = height
        @Volatile var order: IntArray? = null
        /** Decisions CY: its title (a window's 4-second notice is its title). */
        @Volatile var notice = ""
        /** P2F: what a tap on a row does (a menu, as Files, Torrents, Feed and Music open theirs). */
        @Volatile var onTap: (() -> Unit)? = null
        override fun title(): String = notice
        override fun view(): WindowView = WindowView.ListView(model, { n },
            { g, i, r, _ ->
                val k0 = order?.getOrNull(i) ?: i
                if (ink && i in 10 until 20) for (y in r.y until r.y + r.h) for (x in r.x until r.x + r.w)
                    g[x, y] = (((k0 * 73856093) xor ((x shr 1) * 19349663) xor (y * 83492791)) ushr 5 and 15) * 17
                else if (i in ink1) for (y in 0 until r.h) for (x in 0 until r.w)
                    g[r.x + x, r.y + y] = ((((k0 * 73856093) xor (x * 19349663) xor (y * 83492791)) ushr 5 and 7) * 2 + ((x + y) and 1)) * 17
                else for (k in 0..(k0 % 5)) g.fillRect(r.x + 12 + k * 22 + (k0 * 7) % 40, r.y + 6, 14, 12, 120 + 20 * (k % 4)) },
            { g, r, i -> g.fillRect(r.x + 4, r.y + 4, 8 + (i * 13) % 200, r.h - 8, 255) }, { onTap?.invoke() })
        override fun summary() = if (heavy) Summary("M@W#".repeat(24), detail = "detail of $name", more = true) else Summary("summary of $name", detail = "detail")
        override fun saveState(): JsonObject = JsonObject(emptyMap())
        override fun restoreState(state: JsonObject) {}
    }

    internal class Rig(val stage: Int = 5, features: Int = 0xdff, nRows: Int = 4, text: wm.damage.core.text.TextRasterizer = FakeText(),
                      startOn: String? = null, val extra: List<DamageWindow> = emptyList(), names: List<String>? = null,
                      tweak: (ShellSettings) -> ShellSettings = { it }, /** C4 K4F: what the shell's transport is seen through. */ through: (wm.damage.core.transport.Transport) -> wm.damage.core.transport.Transport = { it },
                      /** The rig's one clock: the test's scheduler inside [virtualTest], else the system's. */
                      val vt: RigTime = RigTime.current()) {
        val scope = vt.newScope()
        val tmp = Files.createTempDirectory("damage-windowlist")
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features }
        val t = StartRig(sim, scope, clock = vt::millis, c1StageFile = tmp.resolve("c1-stage").also {
            Files.writeString(it, wm.damage.core.transport.LadderRecord(stage = stage, sessionKib = 256).encode()) }).also { it.eventClock = vt::millis }
        val journal = tmp.resolve("journal.jsonl")
        val persistence = vt.persistence(tmp.resolve("state.json")).also { p ->
            p.put("shell.settings", tweak(ShellSettings().copy(heightMode = 352, cachedText = "on", taps = Taps.REPORT)).toJson())
            if (startOn != null) p.put("shell.state", JsonObject(mapOf("mode" to kotlinx.serialization.json.JsonPrimitive("WINDOW"),
                "current" to kotlinx.serialization.json.JsonPrimitive(startOn))))
        }
        /** C4 K4b: the cached text the shell draws through, for a window that draws text. */
        val ct = CachedText(text)
        val shell = Shell(ct, through(t), persistence, journal, scope, vt) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val rows = names?.mapIndexed { i, n -> Win("w$i", n) } ?: (0 until nRows).map { Win("w$it", "W$it") }
        val right = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        /** C4 K4F (b-4): and what LEFT takes. */
        val left = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        /** K1-2 stage 3b: called with each image RIGHT takes, before the model applies it (the sim's own thread). */
        @Volatile var onImage: ((ByteArray) -> Unit)? = null

        init {
            for (r in rows + extra) shell.register(r)
            sim.imageObserver = { a, img -> if (a == Arm.RIGHT) { onImage?.invoke(img); right += img } else left += img }
            scope.launch { while (true) { synchronized(sim) { val now = vt.millis(); for (a in Arm.entries) sim.conformanceWake(a, now) }; delay(4) } }  // the time read in the wake's own hold of the model's lock (C3 CKA)
        }

        fun notes(kind: String): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it }.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }

        suspend fun until(what: String, maxMs: Long = 60_000, cond: () -> Boolean) =
            vt.until(maxMs, { "$what — liststage ${notes("liststage").takeLast(4)}; mainstage ${notes("mainstage").takeLast(2)}; " +
                "errors ${(notes("pump-error") + notes("error")).takeLast(2)}; " +
                "local ${notes("local").takeLast(3)}; ${shell.quiescenceReport()}" }, cond)

        suspend fun settle(what: String) = until("$what: settled") { shell.isQuiescent() }

        /** Stage FLK3B: [until] deciding on ONE evaluation ON the loop while the shell is idle apart from it
         *  ([Shell.waitIdle]): [cond] runs on the loop and reads the shell directly (never [onLoop]). */
        suspend fun untilIdle(what: String, maxMs: Long = 60_000, cond: () -> Boolean) =
            vt.waitIdle(shell, maxMs, { "$what — liststage ${notes("liststage").takeLast(4)}; local ${notes("local").takeLast(3)}; ${shell.quiescenceReport()}" }, cond = cond)

        fun <T> onLoop(block: () -> T): T = vt.onLoop(shell, { shell.quiescenceReport() }, block)

        /** Every lane done (one evaluation on the loop), then quiescent. */
        suspend fun done(what: String) {
            until("$what: lanes done") { shell.isQuiescent() && onLoop { shell.noticeLaneDoneForTest() && shell.wheelLaneDoneForTest() &&
                shell.windowListLaneDoneForTest() && !shell.cacheWorkInFlight && shell.transitionPhaseForTest() == null } }
            settle(what)
        }

        suspend fun up() {
            shell.start()
            until("the atlas goes live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
            done("the start")
        }

        suspend fun open(id: String) {
            onLoop { shell.services.openWindow(id, null) }
            until("$id in front") { onLoop { shell.currentWindowId() } == id }
            done("open $id")
        }

        /** The window list bound on RIGHT: slot 0 is the window list's, and RIGHT holds its scroll entries (list 1). */
        suspend fun windowBound(what: String) {
            until("$what: the window list bound on RIGHT") { onLoop { shell.slot0ForTest() == "window" && shell.windowBoundForTest().first != null } &&
                synchronized(sim) { sim.bindForTest(Arm.RIGHT).entries.filterNotNull().count { it.list == 1 && !it.tap } == 2 } }
            settle(what)
        }

        fun list(): BoundList = assertNotNull(onLoop { shell.windowBoundForTest().first })
        fun row(): Int = onLoop { shell.windowBoundForTest().second }
        fun q(): Long = onLoop { shell.localQForTest() }
        fun motionMs(): Long = onLoop { shell.windowListBinding.staging?.let { it.t * it.periodInForce * 1000L / 1024 } ?: 0L }

        fun fire(eventId: Int): Int {
            val now = vt.millis()
            for (a in Arm.entries) sim.conformanceInput(a, CfwModes.DEV_RING, eventId.toLong(), 0, now)
            t.ringStockForTest(BoundList.stockEvent(eventId)!!)
            return sim.bindForTest(Arm.RIGHT).seq
        }

        fun entriesOn(a: Arm, list: Int): List<Int> = synchronized(sim) { sim.bindForTest(a).entries.withIndex().filter { it.value?.list == list }.map { it.index } }

        fun panel(left: Boolean): Gray8 {
            val ctx = if (left) sim.left else sim.right
            val g = Gray8(Geometry.PANEL_W, Geometry.PANEL_H)
            for (y in 0 until Geometry.PANEL_H) for (x in 0 until Geometry.PANEL_W) {
                val b = ctx.panel[y * ctx.stride + (x shr 1)].toInt() and 0xFF
                g[x, y] = (if (x and 1 == 0) b shr 4 else b and 0x0F) * 17
            }
            return g
        }

        /** Belief equals both lenses' panels, read ON the loop with nothing else pending. */
        suspend fun assertOracle(what: String) {
            var diff: String? = null
            var read = false
            val deadline = vt.millis() + 30_000
            while (!read && vt.millis() < deadline) {
                vt.checkRunning { "$what: sampling the shell — ${shell.quiescenceReport()}" }
                if (!shell.isQuiescent()) { delay(5); continue }
                val r = shell.sampleIdle {
                    if (synchronized(sim) { listOf(sim.left, sim.right).any { it.motion.slots[wm.damage.core.motion.PopupPrograms.SLOT]?.drawing == true } })
                        return@sampleIdle "timer"
                    val out = StringBuilder()
                    for (left in listOf(true, false)) {
                        val b = shell.comp.expectedLens(left); val g = panel(left)
                        loop@ for (y in 0 until Geometry.PANEL_H) for (x in 0 until Geometry.PANEL_W)
                            if (wm.damage.core.gfx.Pack.level(b[x, y]) * 17 != g[x, y]) { out.append("${if (left) "LEFT" else "RIGHT"} belief != glass at ($x,$y); "); break@loop }
                    }
                    out.toString()
                }
                // a null sample (the loop was not idle when it ran) waits like the timer: on the stepped clock only a delay
                // lets the shell's time, and the deadline's, pass
                if (r == null || r == "timer") delay(5) else { read = true; diff = r }
            }
            assertTrue(read, "$what: the shell never held still to be sampled — ${shell.quiescenceReport()}")
            assertTrue(diff.isNullOrEmpty(), "$what: $diff")
        }

        fun subs(img: ByteArray): List<ByteArray> {
            if (img[0].toInt() != 8) return listOf(img)
            val out = ArrayList<ByteArray>()
            var i = 2
            repeat(img[1].toInt() and 0xFF) {
                val n = (img[i].toInt() and 0xFF) or ((img[i + 1].toInt() and 0xFF) shl 8)
                out += img.copyOfRange(i + 2, i + 2 + n); i += 2 + n
            }
            return out
        }
        fun u16(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
        fun isSub(s: ByteArray, mode: Int, sub: Int) = (s[0].toInt() and 0x7F) == mode && s[1].toInt() == sub
        fun isCommit(s: ByteArray, tag: Int) = isSub(s, 26, 3) && u16(s, 3) == tag
        /** A SET naming list [list] (mode 27 sub 0: byte 5 the list). */
        fun isSetOf(s: ByteArray, list: Int) = isSub(s, 27, CfwModes.BIND_SET) && s[5].toInt() == list
        /** A CLEAR of entry [entry]. */
        fun isClearOf(s: ByteArray, entry: Int) = isSub(s, 27, CfwModes.BIND_CLEAR) && (s[2].toInt() and 0xFF) == entry
        fun isListOf(s: ByteArray, list: Int) = (isSub(s, 27, CfwModes.BIND_LIST) || isSub(s, 27, CfwModes.BIND_LIST_RING)) && s[2].toInt() == list
        /** A DISCARD in slot 0 (mode 26 sub 4: byte 2 the slot, byte 5 the list, bytes 6–7 the cursor). */
        fun isDiscard0(s: ByteArray) = isSub(s, 26, 4) && s[2].toInt() == 0
        fun cacheWrite(img: ByteArray) = (img[0].toInt() and 0x7F) in setOf(12, 19, 25)
        fun since(at: Int): List<List<ByteArray>> = right.drop(at).map { subs(it) }

        /** C4 K4F (b-4): where [s] (an image or a batch's sub-message) draws on a lens: its box or rect, a cached draw's point, null where it draws nothing.
         *  The limit (K4d, pass 2's finding 5): a cached draw (13, 14, 17, 18, 28) is its origin alone, so one that starts outside an area and reaches into it is
         *  not seen; a row's text starts inside its row, which is the case this was made for. */
        fun drawnAt(s: ByteArray, left: Boolean): Rect? {
            fun u8(at: Int) = s[at].toInt() and 0xFF
            fun r16(at: Int) = Rect(u16(s, at), u16(s, at + 2), u16(s, at + 4), u16(s, at + 6))
            val pair = s[0].toInt() and 0x80 != 0
            return when (s[0].toInt() and 0x7F) {
                3 -> (if (pair && !left) 5 else 1).let { Rect(u8(it) * 4, u8(it + 1) * 2, u8(it + 2) * 4, u8(it + 3) * 2) }
                6 -> Rect(0, 0, Geometry.PANEL_W, Geometry.PANEL_H)
                9 -> r16(if (pair && !left) 25 else 9)
                13, 14 -> Rect(u16(s, 3), u16(s, 5), 1, 1)
                17, 18, 28 -> if (pair) Rect(u16(s, if (left) 3 else 5).toShort().toInt(), u16(s, 7).toShort().toInt(), 1, 1) else Rect(u16(s, 3).toShort().toInt(), u16(s, 5).toShort().toInt(), 1, 1)
                21, 22 -> r16(if (pair && !left) 9 else 1)
                else -> null
            }
        }
        /** C4 K4F (b-4; §8.9 "A window's list on text rows": the band's last step is the window's own paint): from the COMMIT of
         *  [s] on, no draw of the phone's meets the areas [pan] drew — a mode-3 box's grain beside them aside (4 px at the sides, 2 above and below). */
        fun nothingDrawnOver(pan: ListStaging.Pan, s: Int, atRight: Int, atLeft: Int, what: String) {
            for (arm in Arm.entries) {
                val imgs = if (arm == Arm.LEFT) left.drop(atLeft) else right.drop(atRight)
                val from = imgs.indexOfFirst { i -> subs(i).any { isCommit(it, s) } }
                assertTrue(from >= 0, "$what: the COMMIT of S $s on $arm")
                val areas = pan.areas(arm == Arm.LEFT).map { Rect(it.x + 4, it.y + 2, it.w - 8, it.h - 4) }
                val over = imgs.drop(from).flatMap { subs(it) }.mapNotNull { x -> drawnAt(x, arm == Arm.LEFT)?.let { r -> if (areas.any { a -> r.x < a.right && a.x < r.right && r.y < a.bottom && a.y < r.bottom }) "mode ${x[0].toInt() and 0x7F} at $r" else null } }
                assertEquals(emptyList(), over, "$what: $arm — drawn by the phone over what the notch drew, $areas")
            }
        }

        fun close() { scope.cancel(); tmp.toFile().deleteRecursively() }
    }

    /** One notch on the bound window list: adopted and committed (a COMMIT of its S on RIGHT), the row moved by its step
     *  (modulo the count on a ring list), no snap-back, belief equal to both lenses once the motion has ended. */
    internal suspend fun notch(r: Rig, eventId: Int, what: String, /** C4 K4F: the phone draws a row after this one (its record was kept). */ paints: Boolean = false) {
        r.settle("$what: before")
        val list = r.list()
        val e = assertNotNull(list.entryFor(eventId))
        val row0 = r.row()
        val at = r.right.size; val atLeft = r.left.size
        val staged = r.onLoop { r.shell.windowListBinding.staging }
        val snaps = r.notes("snapback").size
        val s = r.fire(eventId)
        for (a in Arm.entries) r.until("$what: $a plays the notch in slot 0") { synchronized(r.sim) { r.sim.motionForTest(a).slots[ListStaging.SLOT] != null } }
        delay(((e.program!!.T + 1) * e.period * 1000L) / 1024 + r.q() + 300)
        r.settle("$what: after")
        val want = if (list.ring) (row0 + e.step).mod(list.count) else row0 + e.step
        assertEquals(want, r.row(), "$what: the row moved by its step")
        assertTrue(r.since(at).any { ss -> ss.any { r.isCommit(it, s) } }, "$what: a COMMIT of S $s")
        assertEquals(snaps, r.notes("snapback").size, "$what: no snap-back: ${r.notes("snapback").takeLast(2)}")
        r.assertOracle(what)
        if (!paints && staged?.textRows != null && list.list == WindowListCheck.LIST) r.nothingDrawnOver(staged.pan(ListStaging.WHOLE, e.step), s, at, atLeft, what)
    }

    /** Pin 1 and CK A8: Settings' categories, bound as list 1 in slot 0 at stage 5 — Main's entries CLEARed, entries 3–5
     *  SET on both lenses, the `liststage` notes; a notch down and up fire on both lenses, adopted and COMMITted; END is the
     *  window's own paint with the held band landing after the motion (belief equals both lenses). */
    @Test
    fun settingsCategoriesBindAsList1AndANotchIsLocal_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            val mainMs = r.onLoop { r.shell.mainBinding.staging }
            r.open("settings")
            r.windowBound("Settings")
            for (a in Arm.entries) {
                assertEquals(listOf(3, 4, 5), r.entriesOn(a, 1), "$a holds entries 3–5 for list 1")
                assertEquals(emptyList(), r.entriesOn(a, 0), "$a holds no entry of Main's list")
            }
            val l = r.list()
            assertEquals(1 to 0, l.list to l.slot, "list 1 in slot 0")
            assertTrue(r.notes("liststage").any { it.startsWith("staged — ") } && r.notes("liststage").any { it.startsWith("offered — the window list's") },
                "the liststage notes: ${r.notes("liststage")}")
            println("K12S3a settings: ${r.notes("liststage").filter { it.startsWith("staged") }}")
            notch(r, CfwModes.EV_UPROLL, "a notch down on Settings")
            notch(r, CfwModes.EV_UPROLL, "a second notch down")
            notch(r, CfwModes.EV_DOWNROLL, "a notch up")
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === mainMs, "Main's staging untouched by the window list's")
        } finally { r.close() }
    }

    /** Pin 2: Settings' adjust is a cover — entering it CLEARs entries 3–5 in the act's batch and a notch changes the value,
     *  not the list; leaving it SETs them again with the slot's DISCARD naming the row. */
    @Test
    fun adjustUnbindsAndLeavingBindsAgain_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            r.fire(CfwModes.EV_TAP)                                        // Global (row 0): its rows, a new staging
            r.until("Global's rows open") { r.onLoop { r.shell.slot0ForTest() == "window" && r.shell.windowBoundForTest().first?.count?.let { it > 5 } == true } }
            r.done("Global"); r.windowBound("Global")
            val row = r.row()
            val at = r.right.size
            r.fire(CfwModes.EV_TAP)                                        // Brightness: the adjust level
            r.until("adjusting: slot 0 is nobody's") { r.onLoop { r.shell.slot0ForTest() } == null }
            r.until("entries 3–5 cleared on RIGHT") { r.entriesOn(Arm.RIGHT, 1).isEmpty() }
            r.settle("adjusting")
            val clears = r.since(at).indexOfFirst { ss -> (3..5).all { e -> ss.any { r.isClearOf(it, e) } } }
            assertTrue(clears >= 0 && r.since(at)[clears].any { s -> (s[0].toInt() and 0x7F) !in setOf(24, 26, 27) },
                "the CLEARs of 3–5 ride the act's batch (a frame): ${r.since(at).map { ss -> ss.map { "${it[0]}/${it[1]}" } }}")
            val at2 = r.right.size
            r.fire(CfwModes.EV_UPROLL)                                     // the value moves, not the list
            delay(300); r.settle("a notch while adjusting")
            assertEquals(row, r.onLoop { r.shell.windowBoundForTest().second }, "the cursor did not move")
            assertTrue(r.since(at2).none { ss -> ss.any { r.isSub(it, 26, 3) } }, "no COMMIT while adjusting")
            r.fire(CfwModes.EV_TAP)                                        // leaves the adjust level
            r.windowBound("adjust left")
            val back = r.since(at2).firstOrNull { ss -> ss.any { r.isSetOf(it, 1) } }
            assertNotNull(back, "the SETs of list 1 again")
            assertTrue(back.any { r.isDiscard0(it) && it[5].toInt() == 1 && r.u16(it, 6) == row }, "with the slot's DISCARD naming row $row")
            notch(r, CfwModes.EV_UPROLL, "a notch after the adjust")
        } finally { r.close() }
    }

    /** Pins 3 and 13: Settings → Main → Settings writes nothing of the window list (its staging kept, its mark the same) and
     *  the first notch is local; each change of the list in front CLEARs the old list's entries and SETs the new one's with
     *  the slot's DISCARD naming the new list's row (it stops the other list's locals in slot 0). */
    @Test
    fun keptAcrossMainAndSlot0IsSharedByTheLists_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val ms1 = r.onLoop { r.shell.windowListBinding.staging }
            val mark = r.list().mark
            val wireMark = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[1].mark }
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            notch(r, CfwModes.EV_UPROLL, "a notch on Settings")
            val at = r.right.size
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("back on Main and its list bound on RIGHT") { r.onLoop { r.shell.currentWindowId() == null && r.shell.slot0ForTest() == "main" } && r.entriesOn(Arm.RIGHT, 0).size >= 2 }
            r.done("back on Main")
            val toMain = r.since(at).firstOrNull { ss -> ss.any { r.isSetOf(it, 0) } }
            assertNotNull(toMain, "Main's SETs on its return")
            assertTrue((3..5).all { e -> r.since(at).any { ss -> ss.any { r.isClearOf(it, e) } } }, "list 1's entries CLEARed")
            assertTrue(toMain.any { r.isDiscard0(it) && it[5].toInt() == 0 }, "Main's return names its row in slot 0's DISCARD")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1, "the window list's staging kept while Main is in front")
            val at2 = r.right.size
            r.open("settings")
            r.windowBound("Settings again")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1 && r.list().mark == mark, "the same staging and mark")
            assertEquals(staged, r.notes("liststage").count { it.startsWith("staged") }, "no staging of the window list")
            val lo = ms1!!.start; val hi = ms1.end
            val back = r.since(at2).firstOrNull { ss -> ss.any { r.isSetOf(it, 1) } }
            assertNotNull(back, "list 1's SETs on the return")
            // the riding LIST (decisions U.1: every answer naming a list rides behind its LIST, shift 0, the mark it holds)
            assertTrue(back.filter { r.isListOf(it, 1) }.all { r.u16(it, 7) == 0 && (it[11].toInt() and 0xFF) == wireMark },
                "no new LIST: the glasses hold the staging (only the riding one, shift 0, mark $wireMark): " +
                "${back.filter { r.isListOf(it, 1) }.map { "shift ${r.u16(it, 7)} mark ${it[11].toInt() and 0xFF}" }}")
            assertTrue(back.any { r.isDiscard0(it) && it[5].toInt() == 1 }, "the return's DISCARD names list 1's row")
            println("K12S3a kept across Main: list 1 at $lo..$hi")
            notch(r, CfwModes.EV_UPROLL, "the first notch back on Settings")
        } finally { r.close() }
    }

    /** Pins 5 and 6: Main wins the space. A session started on Settings stages its list with no staging of Main's (from the
     *  region's start, so it lies under the wheel's block); Main's ink-heavy staging laid out over it drops it (never the
     *  reverse: Main's staging stands, and the list is staged again only from Main's end); a list that does not fit there
     *  stays unbound with one note however many pumps follow, and is tried again when its space changes. */
    @Test
    fun mainWinsTheSpaceAndAListThatDoesNotFitStaysUnbound_K12S3a(): Unit = virtualTest {
        val r = Rig(nRows = 8, text = NoisyText(), startOn = "settings")
        try {
            r.up()
            r.windowBound("started on Settings")
            val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertEquals(null, r.onLoop { r.shell.mainBinding.staging }, "no staging of Main's at a start on Settings")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("Main staged") { r.onLoop { r.shell.currentWindowId() == null && r.shell.mainBinding.staging != null && r.shell.mainBinding.counted } }
            r.done("Main")
            // Main grows by its rows' content, one ink-heavy row at a time, each followed by a `Depth` change that stages it
            // whole again (as `WheelResidentTest`'s Main-wins pin), until its staging reaches the list's records
            var depth = 8
            var k = 0
            while (r.onLoop { r.shell.mainBinding.staging?.end ?: 0 } <= ms1.start && k < r.rows.size) {
                r.rows[k++].heavy = true
                val n0 = r.notes("mainstage").count { it.startsWith("staged") || "cannot be staged" in it }
                depth = if (depth == 8) 4 else 8
                r.shell.updateSettings { it.copy(depth = depth) }
                r.until("Main staged whole again at Depth $depth") { r.notes("mainstage").count { it.startsWith("staged") || "cannot be staged" in it } > n0 &&
                    r.onLoop { r.shell.mainBinding.staging == null || r.shell.mainBinding.counted } }
                r.done("Main at Depth $depth")
                if (r.onLoop { r.shell.mainBinding.staging } == null) {
                    r.rows[--k].heavy = false                            // past what Main's region holds: one row lighter
                    r.until("Main staged again one row lighter") { r.onLoop { r.shell.mainBinding.staging != null && r.shell.mainBinding.counted } }
                    r.done("Main one row lighter")
                    break
                }
            }
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging }, "Main staged: ${r.notes("mainstage").takeLast(3)}")
            println("K12S3a Main wins: Main ${main.start}..${main.end}, the list was ${ms1.start}..${ms1.end}; liststage ${r.notes("liststage").takeLast(3)}")
            assertTrue(main.end > ms1.start, "the fixture: Main's heavy staging (to ${main.end}) reaches the list's records (from ${ms1.start})")
            assertTrue(r.notes("liststage").any { it.startsWith("dropped — Main's staging at") && "(Main wins)" in it }, "the list dropped: ${r.notes("liststage")}")
            r.open("settings")
            delay(1_000); r.done("Settings over a heavy Main")
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === main, "Main's staging stands (never the reverse)")
            val again = r.onLoop { r.shell.windowListBinding.staging }
            if (again != null) {
                assertTrue(again.start >= main.end, "staged again only from Main's end: ${again.start} < ${main.end}")
                println("K12S3a Main wins: the list staged again at ${again.start}..${again.end}")
            } else {
                val refusals = r.notes("liststage").filter { "cannot be staged" in it }
                assertEquals(1, refusals.size, "one note for a list that does not fit: ${r.notes("liststage")}")
                assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound")
                println("K12S3a does not fit: ${refusals.single()}")
                for (w in r.rows) w.heavy = false
                r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
                r.until("Main again") { r.onLoop { r.shell.currentWindowId() } == null }
                r.done("Main again")        // its return paints the lighter rows again: they changed in the heavy staging
                // K1-2 S1 §1.2, B083 S3: a row that changed in the last staging keeps the largest band slot and its strip
                // room for the next staging; the one after it, with no change between, lays the rows out at their own sizes
                repeat(2) {
                    val n0 = r.notes("mainstage").count { it.startsWith("staged") || "cannot be staged" in it }
                    depth = if (depth == 8) 4 else 8
                    r.shell.updateSettings { it.copy(depth = depth) }
                    r.until("Main staged whole again at Depth $depth") { r.notes("mainstage").count { it.startsWith("staged") || "cannot be staged" in it } > n0 &&
                        r.onLoop { r.shell.mainBinding.staging == null || r.shell.mainBinding.counted } }
                    r.done("Main at Depth $depth")
                }
                r.until("Main smaller") { r.onLoop { r.shell.mainBinding.staging?.let { it.end < main.end && r.shell.mainBinding.counted } == true } }
                r.done("Main smaller")
                r.open("settings")
                r.windowBound("tried again in the larger space")
            }
        } finally { r.close() }
    }

    /** Pin 7 (its first half): a row count change of the list in front makes a new staging with a new mark — the old one
     *  dropped ("rows changed"), the list unbound meanwhile, then a LIST of the new count and its SETs. */
    @Test
    fun aCountChangeMakesANewStagingWithANewMark_K12S3a(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 6, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val m1 = r.list().mark
            val at = r.right.size
            win.n = 7
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("a new staging of 7 rows") { r.onLoop { r.shell.windowBoundForTest().first?.let { it.count == 7 } == true } }
            r.windowBound("7 rows")
            assertTrue(r.list().mark != m1, "a new mark")
            assertTrue(r.notes("liststage").any { it.startsWith("dropped — the window list's rows changed (6 staged, 7 now)") }, "${r.notes("liststage")}")
            assertTrue(r.since(at).any { ss -> ss.any { r.isListOf(it, 1) && r.u16(it, 5) == 7 } }, "a LIST of 7 rows")
            notch(r, CfwModes.EV_UPROLL, "a notch on the new staging")
        } finally { r.close() }
    }

    /** Decisions D6 (GJ 6; stage RACE; seed 100101104's shape): one notch, one row. Two notches the glasses draw and report
     *  on the bound window list, the second inside the first one's carry (its burst joins it), then the list withdrawn
     *  under its own window (its view's count changes) before either stock message comes: the rules keep both owes, so
     *  both messages pay them — two notches, two rows. With the owes dropped at the withdrawal, as a leaving drops a
     *  joined carry, each message moved the cursor a second row. */
    @Test
    fun aNotchsLateEchoAfterItsListIsWithdrawnUnderItsWindowMovesNoSecondRow_D6(): Unit = runBlocking {   // real time: see [twoNotchesThenWithdraw]
        val win = Win("lw", "Listy", n = 6, list = true)
        val r = Rig(extra = listOf(win))
        try {
            // the two late echoes, in the evaluation that sees the rules told the withdrawal
            val row0 = twoNotchesThenWithdraw(r, win) { repeat(2) { r.t.ringStockForTest(BoundList.stockEvent(CfwModes.EV_UPROLL)!!) } }
            r.until("a new staging of 7 rows") { r.onLoop { r.shell.windowBoundForTest().first?.let { it.count == 7 } == true } }
            r.windowBound("7 rows")
            assertEquals(row0 + 2, r.row(), "two notches, two rows (from $row0; counters ${localCounts(r)})")
            r.assertOracle("at rest")
        } finally { r.close() }
    }

    /** D6, the shell's half: the owes are kept only while the withdrawn list's own window stays in front with nothing over
     *  it (`Shell.localPlace`) — a notice over it ends them as a leaving does: the joined carry's two owes go at once,
     *  inside the second notch's burst (kept, they would last to that burst's SETTLE and its carry). */
    @Test
    fun aNoticeOverTheWithdrawnListsWindowEndsItsKeptOwes_D6(): Unit = runBlocking {   // real time: see [twoNotchesThenWithdraw]
        val win = Win("lw", "Listy", n = 6, list = true)
        val r = Rig(extra = listOf(win))
        try {
            var expired0 = -1                                   // the notice posted in the evaluation that sees the withdrawal told
            twoNotchesThenWithdraw(r, win) {
                expired0 = r.shell.localCountsForTest()["owesExpired"] ?: 0
                r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("TEST · a", "t", "a notice over the window", "12:00"))
            }
            r.until("the kept owes end under the notice, the burst still open") {
                r.onLoop { (r.shell.localCountsForTest()["owesExpired"] ?: 0) == expired0 + 2 && r.shell.localBurstOpenForTest() } }
        } finally { r.close() }
    }

    private fun localCounts(r: Rig) = r.onLoop { r.shell.localCountsForTest() }

    /** D6's scene: [win]'s list bound; a notch drawn and reported on both lenses, its burst's lone SETTLE carrying its owe
     *  (its stock message held back), a second notch inside that carry (its burst joins it), then the view's count changed
     *  — the list withdrawn under its window, the rules told in the pump that drops the staging. Returns the first row.
     *  Decisions D12 item 5: each timed step is taken on the loop in the one evaluation that sees its premise — the second
     *  notch where the first burst is seen closed, [atWithdrawal] where the rules are seen told the withdrawal — so no
     *  wait of the test's own thread falls inside the carry's 250 ms or the burst's Q. Its two tests stay on real time: the
     *  withdrawal is seen only while the shell re-stages and offers the list again, which takes no time on a stepped clock
     *  (the instant transport answers within the step), so a wait that evaluates once a step never sees `localFront` -1. */
    private suspend fun twoNotchesThenWithdraw(r: Rig, win: Win, atWithdrawal: () -> Unit): Int {
        r.up(); r.open("lw"); r.windowBound("Listy")
        val row0 = r.row()
        fun hook() { val now = r.vt.millis(); for (a in Arm.entries) r.sim.conformanceInput(a, CfwModes.DEV_RING, CfwModes.EV_UPROLL.toLong(), 0, now) }
        hook()
        r.until("the first notch adopted") { r.row() == row0 + 1 }
        // inside the 250 ms the SETTLE carries its owe
        r.until("its burst's lone SETTLE, the second notch fired") { r.onLoop { !r.shell.localBurstOpenForTest() && run { hook(); true } } }
        r.until("the second notch adopted") { r.row() == row0 + 2 }
        win.n = 7
        r.onLoop { r.shell.services.requestRender(win) }
        r.until("list 1 withdrawn, the rules told") { r.onLoop { (r.shell.localFrontForTest() == -1).also { if (it) atWithdrawal() } } }
        return row0
    }

    /** Pin 11 (the half that is not stage 4's): a Select from the bound categories — the window list's entries CLEARed on
     *  the out half, no SET of list 1 while the transition runs, and the new level staged and bound after the run. */
    @Test
    fun aSelectFromABoundListStagesTheNewLevelAfterTheRun_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            val at = r.right.size
            // The run's start: the first image RIGHT takes with the run in hand. A wait looks once a step, after an image
            // written at the run's start; the rig's image hook runs on the scheduler's thread, as the loop does.
            var runFrom = -1
            r.onImage = { _ -> if (runFrom < 0 && r.shell.transitionPhaseForTest() != null) runFrom = r.right.size }
            r.fire(CfwModes.EV_TAP)
            r.until("a transition in hand") { r.onLoop { r.shell.transitionPhaseForTest() } != null }
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.onImage = null
            assertTrue(runFrom >= 0, "an image taken with the run in hand")
            val runTo = runEnd(r, at)                                       // K1-2 stage 4a: the run's end as the wire has it
            assertTrue((3..5).all { e -> r.since(at).take(runTo - at).any { ss -> ss.any { r.isClearOf(it, e) } } }, "the CLEARs of 3–5 by the run's end")
            fun words(ss: List<ByteArray>) = ss.filter { (it[0].toInt() and 0x7F) in setOf(26, 27) }.joinToString(" ") { "${it[0].toInt() and 0x7F}/${it[1]}:" + it.drop(2).take(6).joinToString(",") { b -> "${b.toInt() and 0xFF}" } }
            assertTrue(r.right.toList().subList(runFrom, runTo).none { img -> r.subs(img).any { r.isSetOf(it, 1) } }, "no SET of list 1 in the run: " +
                r.since(at).withIndex().joinToString(" | ") { (i, ss) -> "${if (i + at in runFrom until runTo) "RUN " else ""}${words(ss)}" } +
                " — local ${r.notes("local").takeLast(6)}; liststage ${r.notes("liststage").takeLast(4)}")
            r.done("Global"); r.windowBound("Global, after the run")
            assertTrue(r.notes("liststage").count { it.startsWith("staged") } > staged, "the new level staged")
            notch(r, CfwModes.EV_UPROLL, "a notch on Global")
        } finally { r.close() }
    }

    /** Pin 12: a wrap notch on a ring list 1 (Global's rows at 352): RIGHT's report carries field 18, it is adopted modulo
     *  the count, and the list was bound with LIST-RING naming list 1. */
    @Test
    fun aWrapNotchOnARingList1_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val at = r.right.size
            r.fire(CfwModes.EV_TAP)
            r.until("Global's rows bound") { r.onLoop { r.shell.slot0ForTest() == "window" && r.shell.windowBoundForTest().first?.count?.let { it > 5 } == true } }
            r.done("Global"); r.windowBound("Global")
            assertTrue(r.list().ring, "Global's rows at 352 are a ring list")
            assertTrue(r.since(at).any { ss -> ss.any { r.isSub(it, 27, CfwModes.BIND_LIST_RING) && it[2].toInt() == 1 } }, "a LIST-RING naming list 1")
            assertEquals(0, r.row(), "at the first row")
            val s = r.onLoop { r.sim.bindForTest(Arm.RIGHT).seq } + 1
            notch(r, CfwModes.EV_DOWNROLL, "a notch up across the wrap")
            assertEquals(r.list().count - 1, r.row(), "the last row, adopted modulo the count")
            assertTrue(r.notes("applied").any { it.startsWith("S $s ") && " list 1 " in it && it.contains(" wrapped") },
                "RIGHT's report carries field 18 = 1 on list 1: ${r.notes("applied").takeLast(2)}")
        } finally { r.close() }
    }

    /** Pin 14 (BF per list): steps measured on the window list raise its period and never Main's. */
    @Test
    fun theWindowListsStepsNeverMoveMainsPeriod_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            val mainP = r.onLoop { r.shell.periodInForceForTest() }
            r.open("settings")
            r.windowBound("Settings")
            for (a in Arm.entries) r.sim.motionForTest(a).stepUsForTest = 30_000L
            var k = 0
            while (r.onLoop { r.shell.windowListBinding.staging?.periodInForce } == r.onLoop { r.shell.windowListBinding.staging?.period } && k < 4) {
                r.fire(if (r.row() < r.list().count - 2) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL); k++
                delay(r.motionMs() + r.q() + 300); r.settle("slow notch $k")
            }
            val (mw, ww) = r.onLoop { r.shell.stepWindowsForTest() }
            assertTrue(ww.isNotEmpty() && ww.all { it == 30_000L }, "the window list's samples: $ww")
            assertEquals(emptyList(), mw.filter { it == 30_000L }, "none of them is Main's")
            assertTrue(r.notes("liststage").any { it.startsWith("period ") }, "the window list's period raised: ${r.notes("liststage").filter { it.startsWith("period") }}")
            assertEquals(mainP, r.onLoop { r.shell.periodInForceForTest() }, "Main's period not moved")
        } finally { r.close() }
    }

    /** Pin 4 (with decisions CV's effect change): an effect changed in Settings re-makes Main's pans inside Main's span (its
     *  covered re-make) and the window list's inside its own — no new staging of either — and a notch on the window list
     *  after both plays its whole motion (no instance closed short). */
    @Test
    fun anEffectChangeKeepsTheStagingsAndMainsReMakeMeetsNoList1Instance_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            r.shell.updateSettings { it.copy(scrollEffect = "slide") }
            r.until("both re-makes counted") { r.notes("liststage").any { it.startsWith("pans switched") } &&
                r.onLoop { r.shell.mainBinding.reprogram?.record?.state } == wm.damage.core.shell.StagedRecord.State.PROVEN }
            r.done("after the change")
            val mr = assertNotNull(r.onLoop { r.shell.mainBinding.reprogram?.record })
            assertTrue(mr.off >= main.start && mr.off + mr.encoded.size <= main.end, "Main's re-make inside Main's span")
            assertTrue(mr.off + mr.encoded.size <= ms1.start || mr.off >= ms1.end, "and outside the window list's records")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1 && r.onLoop { r.shell.mainBinding.staging } === main, "no new staging of either")
            assertEquals(wm.damage.core.motion.ScrollEffect.SLIDE, ms1.motion?.effect, "the window list plays Slide")
            val short0 = r.onLoop { r.shell.localCountsForTest()["localClosedShort"] ?: 0 }
            notch(r, CfwModes.EV_UPROLL, "a notch after the re-makes")
            assertEquals(short0, r.onLoop { r.shell.localCountsForTest()["localClosedShort"] ?: 0 }, "no instance closed short")
        } finally { r.close() }
    }

    /** Decisions CV: the wheel's block placed again over a window list already staged in its bytes — the list yields (its
     *  staging drops, its entries CLEARed before the block's write) and is staged again below the block. C3 DW-1b-1
     *  (decisions DE, §4 of the second review): the order is read from RIGHT's recording — the batch CLEARing entries 3–5
     *  comes before the first cache write into the block's new bytes. */
    @Test
    fun theWheelsBlockPlacedOverTheListMakesItYield_K12S3a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            r.fire(CfwModes.EV_TAP)
            r.until("Global's rows bound") { r.onLoop { r.shell.slot0ForTest() == "window" && r.shell.windowBoundForTest().first?.count?.let { it > 5 } == true } }
            r.done("Global"); r.windowBound("Global")
            val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val base0 = assertNotNull(r.onLoop { r.shell.wheelBlockForTest() }).base
            assertEquals(base0, ms1.end, "the list lies flush below the block")
            val at = r.right.size
            r.onLoop { r.shell.register(Win("w9", "W9")) }                 // one more cell: the block placed again, larger
            r.until("the block placed again") { r.onLoop { r.shell.wheelBlockForTest()?.base?.let { it < base0 } == true } }
            r.done("the block again"); r.windowBound("Global again")
            val b1 = assertNotNull(r.onLoop { r.shell.wheelBlockForTest() })
            val imgs = r.right.drop(at)
            val clearAt = imgs.indexOfFirst { img -> r.subs(img).let { ss -> (3..5).all { e -> ss.any { r.isClearOf(it, e) } } } }
            val writeAt = imgs.indexOfFirst { img -> (img[0].toInt() and 0x7F) in setOf(19, 25) &&
                ShipVectors.cacheWrites(img).any { (off, d) -> off < base0 && off + d.size > b1.base } }
            assertTrue(clearAt >= 0 && writeAt > clearAt, "the list's CLEAR of 3–5 (RIGHT's image $clearAt) before the block's first write into its new bytes (image $writeAt)")
            val ms2 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertTrue(ms2 !== ms1 && ms2.end <= b1.base, "staged again below the block: ${ms2.start}..${ms2.end}, the block at ${b1.base}")
            assertTrue(r.notes("liststage").any { it.startsWith("dropped — the wheel's block goes at") }, "${r.notes("liststage")}")
        } finally { r.close() }
    }

    /**
     * Pin 9 (the K1-2 spec §4, §8; decisions BC O8, CV; `MOTION.md` §7: one Scroll effect per app, in its own category):
     * Files plays Slide while Main plays Depth — its `Scroll effect` row (default · None · Depth · Slide · Fall) set to Slide
     * stages Files' list with Slide's pans while Main's staging stays Depth's; set back to "default" it follows `Animations`
     * — Depth, then Fall, then Crush (which a window's list plays as Slide, the row saying so) — each change by the pans'
     * re-make alone, the staging and its mark kept. Without the per-app effect: one effect everywhere.
     */
    @Test
    fun filesPlaysSlideWhileMainPlaysDepth_K12S3c(): Unit = virtualTest {
        val r = Rig(extra = listOf(Win("files", "Files", n = 6, list = true)))
        try {
            r.up()
            val rows = r.onLoop { r.shell.settingsApps().first { it.first == "Files" }.second }
            assertEquals(listOf("Font", "Font size", "Font style", "Depth", Shell.APP_SCROLL_ROW), rows.map { it.name }, "the row beside Font and Depth")
            val row = rows.last()
            assertEquals(listOf("default", "None", "Depth", "Slide", "Fall"), r.onLoop { row.options() })
            assertEquals("default", r.onLoop { row.current() })
            r.onLoop { row.apply("Slide") }                                    // as Settings' tap applies it, on the loop
            assertEquals("Slide", r.onLoop { row.current() })
            r.done("Files' row set to Slide")
            val main = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            assertEquals(ScrollEffect.DEPTH, r.onLoop { main.motion?.effect }, "Main plays Animations' Depth")
            r.open("files")
            r.windowBound("Files")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            assertEquals(ScrollEffect.SLIDE to ScrollEffect.SLIDE, r.onLoop { ms.motion?.effect to ms.plays.effect }, "Files' list plays its own Slide")
            assertTrue(r.notes("liststage").any { it.startsWith("staged — ") && "Slide (the row of Files)" in it }, "the staged note names the effect: ${r.notes("liststage")}")
            notch(r, CfwModes.EV_UPROLL, "a notch on Files")
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === main && r.onLoop { main.motion?.effect } == ScrollEffect.DEPTH, "Main's staging still Depth's")
            val mark = r.list().mark
            suspend fun plays(what: String, asked: ScrollEffect, plays: ScrollEffect) {
                r.until("$what: Files' pans re-made and switched") { r.onLoop { ms.motion?.effect == asked } }
                r.done(what); r.windowBound(what)
                assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms && r.list().mark == mark, "$what: the staging and its mark kept")
                assertEquals(asked to plays, r.onLoop { ms.motion?.effect to ms.plays.effect }, what)
                notch(r, CfwModes.EV_UPROLL, "$what: a notch")
            }
            r.onLoop { row.apply("default") }
            plays("default with Animations at Depth", ScrollEffect.DEPTH, ScrollEffect.DEPTH)
            assertTrue(r.notes("liststage").any { it.startsWith("pans re-made — ") && "the effect from Animations', the row of Files at default" in it }, "${r.notes("liststage").takeLast(4)}")
            r.shell.updateSettings { it.copy(scrollEffect = "fall") }
            plays("default with Animations at Fall", ScrollEffect.FALL, ScrollEffect.FALL)
            r.shell.updateSettings { it.copy(scrollEffect = "crush") }
            plays("default with Animations at Crush", ScrollEffect.CRUSH, ScrollEffect.SLIDE)
            assertEquals("default (plays Slide)", r.onLoop { row.current() }, "the row says what a window's list plays for Crush")
            assertTrue(r.notes("liststage").any { it.startsWith("Scroll effect Crush plays Slide") }, "${r.notes("liststage").takeLast(4)}")
            // C3 DM-2a: Matrix on a window's list plays Depth (its form plays None, Depth, Slide and Fall), said
            r.shell.updateSettings { it.copy(scrollEffect = "matrix") }
            plays("default with Animations at Matrix", ScrollEffect.MATRIX, ScrollEffect.DEPTH)
            assertEquals("default (plays Depth)", r.onLoop { row.current() }, "the row says what a window's list plays for Matrix")
            assertTrue(r.notes("liststage").any { it.startsWith("Scroll effect Matrix plays Depth") }, "${r.notes("liststage").takeLast(4)}")
        } finally { r.close() }
    }

    /** Below stage 5 nothing of the window list is sent: Settings at stage 4 on 256 KiB stages nothing, no SET names list 1,
     *  and no `liststage` note is written. */
    @Test
    fun belowStage5NothingOfTheWindowListIsSent_K12S3a(): Unit = virtualTest {
        val r = Rig(stage = 4, features = 0x5ff)
        try {
            r.up()
            val at = r.right.size
            r.open("settings")
            delay(1_000); r.done("Settings at stage 4")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() })
            assertEquals(null, r.onLoop { r.shell.windowListBinding.staging })
            assertTrue(r.since(at).none { ss -> ss.any { r.isSetOf(it, 1) || r.isListOf(it, 1) } }, "nothing names list 1")
            assertEquals(emptyList(), r.notes("liststage"))
            // K1-2 stage 3c: an app's `Scroll effect` row is not shown below stage 5, and its category's rows are the same
            // objects at every read (Settings matches a staged row by identity)
            val w0 = r.onLoop { r.shell.settingsApps().first { it.first == "W0" }.second }
            assertEquals(listOf("Font", "Font size", "Font style", "Depth"), w0.map { it.name }, "no Scroll effect row below stage 5")
            assertTrue(r.onLoop { r.shell.settingsApps().first { it.first == "W0" }.second }.zip(w0).all { (a, b) -> a === b }, "the same rows")
        } finally { r.close() }
    }

    /**
     * Decisions CT, CV (a reading, not a pin): each Settings list at stage 5 on 256 KiB against the room list 1 has — Global's
     * rows, Animations as it is now (five rows) and each of its tier sub menus, and his eight app categories with as many
     * rows as his have (test rows: On/Off rows of real-looking names beside the shell's style rows; FakeText faces) — at the
     * four heights, with Main's eight rows staged. Each list either staged and bound, or refused with one note; the table
     * is printed (`K12S3a room`).
     */
    @Test
    fun eachSettingsListAgainstTheRoomForList1_K12S3a(): Unit = virtualTest {
        val r = Rig(names = HIS_APPS.map { it.first })
        try {
            r.up()
            val style = r.onLoop { r.shell.settingsApps().first { it.first == "Reader" }.second.size }
            for ((w, app) in r.rows.zip(HIS_APPS)) w.appRows = maxOf(0, app.second - style)
            val table = ArrayList<String>()
            suspend fun read(h: Int, what: String) {
                r.done("$h $what")
                val line = r.onLoop {
                    r.shell.windowListBinding.staging?.let { ms -> "${ms.rows} rows: ${ms.end - ms.start} B at ${ms.start}..${ms.end} in ${ms.regionEnd - ms.regionStart} B " +
                        "(${ms.regionStart}..${ms.regionEnd}), ${ms.start - ms.regionStart} B to spare${if (ms.ring) ", ring" else ""}${if (ms.progSlots == null) ", ONE pan slot" else ""}" }
                } ?: "NOT STAGED: ${r.notes("liststage").lastOrNull { "cannot be staged" in it }}"
                table += "h$h $what: $line"
            }
            suspend fun to(row: Int) {
                while (true) {
                    val at = r.onLoop { r.shell.focusedRowForTest() }
                    if (at == row) break
                    val step = if (at < row) 1 else -1
                    r.fire(if (step > 0) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL)
                    r.until("row ${at + step}") { r.onLoop { r.shell.focusedRowForTest() } == at + step }
                    delay(r.motionMs() + r.q() + 200); r.settle("at row ${at + step}")
                }
            }
            suspend fun into(what: String) { r.fire(CfwModes.EV_TAP); r.untilIdle("into $what") { r.shell.transitionPhaseForTest() == null } }
            suspend fun back() { r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK); delay(200); r.untilIdle("back") { r.shell.transitionPhaseForTest() == null } }
            r.open("settings")
            for (h in listOf(288, 352, 416, 480)) {
                r.shell.updateSettings { it.copy(heightMode = h) }
                read(h, "categories")
                for (c in 0 until 2 + HIS_APPS.size) {
                    to(c); into("category $c")
                    val name = if (c == 0) "Global" else if (c == 1) "Animations" else HIS_APPS[c - 2].first
                    read(h, name)
                    if (c == 1) {
                        val tiers = r.onLoop { r.shell.windowListBinding.staging?.rows } ?: 5
                        for (t in 0 until tiers) { to(t); into("tier $t"); read(h, "Animations tier $t"); back() }
                    }
                    back()
                }
            }
            println("K12S3a room (test rows, FakeText, Main's eight rows staged; measured on the model):\n" + table.joinToString("\n"))
            assertTrue(table.size >= 4 * 11, "every list read: ${table.size}")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ K1-2 stage 3b

    /** Main staged, counted and bound on RIGHT, with nothing else in hand. */
    private suspend fun mainBound(r: Rig, what: String) {
        r.until("$what: Main bound on RIGHT") { r.onLoop { r.shell.currentWindowId() == null && r.shell.slot0ForTest() == "main" &&
            r.shell.mainBinding.counted } && r.entriesOn(Arm.RIGHT, 0).size >= 2 }
        r.done(what)
    }

    /** The reorder case (the K1-2 spec §1 and §6, "Order: row re-stages"; decisions BC O5): two rows on screen trade places in
     *  a bound window list of the same count — row 1 below the band and row 11, shown above it by the wrap. The compose
     *  compare finds both; each is re-staged by withdrawal (its entries CLEARed, its strip segments written, the SETs again),
     *  one per 5 s, with no new staging and the mark kept, and a notch after is local with belief equal to both lenses.
     *  Without the compare only the round-robin finds them: row 11 a minute after the staging. */
    @Test
    fun aReorderOnScreenIsReStagedRowByRowWithTheMarkKept_K12S3b(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 12, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val mark = r.list().mark
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            assertEquals(0, r.row())
            val shown = r.onLoop { r.shell.layout }.let { l -> (1..l.rowsBelow).toList() + (1..l.rowsAbove).map { 12 - it } }
            assertTrue(1 in shown && 11 in shown, "rows 1 and 11 both on screen at row 0: $shown")
            val (bytes0, marks0) = r.onLoop { r.shell.windowListBinding.restagedBytes to r.shell.windowListBinding.composeMarks }
            val at = r.right.size
            val t0 = r.vt.millis()
            win.order = IntArray(12) { it }.also { it[1] = 11; it[11] = 1 }
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("rows 1 and 11 re-staged", 12_000) { r.notes("liststage").count { it.startsWith("row 1 re-staged") || it.startsWith("row 11 re-staged") } == 2 }
            val took = r.vt.millis() - t0
            r.windowBound("offered again")
            val (bytes1, marks1) = r.onLoop { r.shell.windowListBinding.restagedBytes to r.shell.windowListBinding.composeMarks }
            println("K12S3b reorder: rows 1 and 11 re-staged ${bytes1 - bytes0} B in ${took} ms of the rig's stepped clock (one per 5 s); compose marks ${marks1 - marks0}; " +
                "${r.notes("liststage").filter { it.startsWith("withdrawn") || "re-staged" in it }.takeLast(4)}")
            assertTrue(marks1 - marks0 >= 2, "the compose compare marked the two rows")
            assertTrue(r.notes("liststage").count { it.startsWith("withdrawn — row 1 changed: its strip segment(s)") || it.startsWith("withdrawn — row 11 changed: its strip segment(s)") } == 2, "each withdrawn for its strip write")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms && r.list().mark == mark, "the same staging and mark")
            assertEquals(staged, r.notes("liststage").count { it.startsWith("staged") }, "no new staging")
            assertTrue(r.notes("liststage").none { it.startsWith("dropped") }, "${r.notes("liststage")}")
            // the path on RIGHT: the CLEARs of 3–5, the strip's write, then the SETs again
            val imgs = r.right.drop(at)
            val clearAt = imgs.indexOfFirst { img -> r.subs(img).any { r.isClearOf(it, 3) } }
            val writeAt = imgs.indexOfFirst { r.cacheWrite(it) }
            val setAt = imgs.indices.firstOrNull { it > writeAt && r.subs(imgs[it]).any { s -> r.isSetOf(s, 1) } } ?: -1
            assertTrue(clearAt in 0 until writeAt && setAt > writeAt, "CLEAR at $clearAt, the write at $writeAt, the SETs at $setAt of RIGHT's images")
            r.onLoop { r.shell.services.requestRender(win) }
            r.done("composed again")
            assertEquals(marks1, r.onLoop { r.shell.windowListBinding.composeMarks }, "once re-staged, a compose marks nothing")
            r.assertOracle("re-staged")
            notch(r, CfwModes.EV_UPROLL, "a notch after the re-stages")
            notch(r, CfwModes.EV_DOWNROLL, "and back")
        } finally { r.close() }
    }

    /** Pin 8 (the K1-2 spec §8): an adjusted value is re-staged within 5 s and the next notch's END shows it. Global's
     *  `Presence` (row 3; row 4 since POP P7w's `Popover width`: found by its name) adjusted from `dim at rest` to `away at
     *  rest` under the band: leaving the adjust level, the row is re-staged (the band's picture changed with the row unmoved —
     *  the compose compare's band half), and a notch down then ends with RIGHT's panel, read before the first image after the
     *  motion's end, showing that row above the band as the window paints it. Without: the old value at that notch's END and
     *  every one after, until the round-robin reaches the row. */
    @Test
    fun anAdjustedValueIsReStagedWithin5sAndTheNextNotchsEndShowsIt_K12S3b(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            r.fire(CfwModes.EV_TAP)                                        // Global
            r.until("Global's rows open") { r.onLoop { r.shell.slot0ForTest() == "window" && r.shell.windowBoundForTest().first?.count?.let { it > 10 } == true } }
            r.done("Global"); r.windowBound("Global")
            // `Presence` by its name: row 3 until POP P7w's `Popover width` after Depth, row 4 since
            val p = r.onLoop { r.shell.settingsWindowForTest().globalRowNamesForTest().indexOf("Presence") }
            assertTrue(p > 0, "Global has a `Presence` row")
            for (k in 1..p) notch(r, CfwModes.EV_UPROLL, "to row $k")
            assertEquals(p, r.row(), "at Presence")
            r.done("at Presence")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val restaged0 = r.notes("liststage").count { it.startsWith("row $p re-staged") }
            assertEquals(1, r.onLoop { r.shell.settings.presence }, "the fixture: dim at rest")
            r.fire(CfwModes.EV_TAP)                                        // the adjust level
            r.until("adjusting") { r.onLoop { r.shell.slot0ForTest() } == null }
            r.settle("adjusting")
            r.fire(CfwModes.EV_DOWNROLL)                                   // dim at rest → away at rest
            r.until("Presence changed") { r.onLoop { r.shell.settings.presence } == 0 }
            r.settle("the value moved")
            r.fire(CfwModes.EV_TAP)                                        // kept: the adjust level left
            val t0 = r.vt.millis()
            r.until("row $p re-staged", 8_000) { r.notes("liststage").count { it.startsWith("row $p re-staged") } > restaged0 }
            val took = r.vt.millis() - t0
            r.windowBound("offered again")
            println("K12S3b adjusted value: row $p re-staged $took ms of the rig's stepped clock after the adjust level was left; " +
                "${r.notes("liststage").lastOrNull { it.startsWith("row $p re-staged") }}")
            assertTrue(took < ListBinding.RESTAGE_PACE_MS, "within 5 s: $took ms")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the same staging (a row re-staged keeps it)")
            // the next notch: RIGHT's panel at its END — read before the first image RIGHT takes after the motion's end
            val l = r.onLoop { r.shell.layout }
            val go = java.util.concurrent.atomic.AtomicBoolean(false)
            val end = java.util.concurrent.atomic.AtomicReference<Gray8?>(null)
            r.onImage = { _ ->
                if (go.get() && end.get() == null && synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.drawing != true })
                    end.set(r.panel(false))
            }
            r.settle("before the notch")
            val e = assertNotNull(r.list().entryFor(CfwModes.EV_UPROLL))
            r.fire(CfwModes.EV_UPROLL)
            r.until("RIGHT plays the notch") { synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[ListStaging.SLOT]?.drawing == true } }
            go.set(true)
            delay(((e.program!!.T + 1) * e.period * 1000L) / 1024 + r.q() + 300)
            r.settle("after the notch")
            r.onImage = null
            assertEquals(p + 1, r.row(), "the notch moved the row")
            r.assertOracle("after the notch")
            val endPanel = assertNotNull(end.get(), "an image after the motion's end (the held band)")
            val fin = r.panel(false)
            val y0 = l.lens.y - l.rowH
            val x0 = l.content.x + 24
            val x1 = l.content.x + l.content.w - wm.damage.core.geom.Layout.RAIL_W - 24
            var diff = 0
            for (y in y0 + 1 until l.lens.y - 1) for (x in x0 until x1) if (endPanel[x, y] != fin[x, y]) diff++
            assertEquals(0, diff, "the notch's END shows row $p (above the band) as the window paints it — $diff px differ")
        } finally { r.close() }
    }

    /** Pin 6's content half (the K1-2 spec §6; decisions AF.6, AL.1, DE): a window list refused for its space (40 rows at
     *  352, ten of them off screen drawn as noise: a strip the space below the wheel's block cannot hold) stays unbound with one note through
     *  composes and a phone-drawn notch that change nothing it draws, and is tried again — painted and refused once more,
     *  with no second note — when the rows on screen draw otherwise. Without: never tried again until its rows, layout,
     *  planes or space change. (A list refused for its row count is never tried again on a content change:
     *  [aListRefusedForItsRowCountPaintsNoRow_K12S4a].) */
    @Test
    fun aListThatDoesNotFitIsTriedAgainOnAContentChange_K12S3b(): Unit = virtualTest {
        val win = Win("nw", "Long", n = 40, list = true).also { it.ink = true }
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("nw")
            r.until("refused") { r.onLoop { r.shell.windowListRefusalsForTest() } >= 1 }
            r.done("refused")
            val refusal = r.notes("liststage").filter { "cannot be staged" in it }
            println("K12S3b does not fit: $refusal")
            assertEquals(1, refusal.size, "one note: ${r.notes("liststage")}")
            assertTrue(refusal.none { "more than a bound list holds" in it || "taller than a record" in it || "nowhere to go" in it },
                "refused for its space, not its row count: $refusal")
            for (k in 1..3) { r.onLoop { r.shell.services.requestRender(win) }; delay(200); r.done("compose $k") }
            r.fire(CfwModes.EV_UPROLL)                                     // unbound: the phone draws it, as today
            r.until("the row moved") { r.onLoop { r.shell.focusedRowForTest() } == 1 }
            delay(300); r.done("a notch drawn by the phone")
            assertEquals(1, r.onLoop { r.shell.windowListRefusalsForTest() }, "not tried again while nothing it draws changed")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound")
            win.order = IntArray(40) { it + 3 }                            // every row draws otherwise
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("tried again on the content change", 20_000) { r.onLoop { r.shell.windowListRefusalsForTest() } == 2 }
            r.done("refused again")
            assertEquals(1, r.notes("liststage").count { "cannot be staged" in it }, "still one note: ${r.notes("liststage")}")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound")
            for (k in 1..2) { r.onLoop { r.shell.services.requestRender(win) }; delay(200); r.done("compose again $k") }
            assertEquals(2, r.onLoop { r.shell.windowListRefusalsForTest() }, "and not again while nothing changes")
        } finally { r.close() }
    }

    /** The compose compare against rows that did not change (its cost is the phone's CPU: a mark is a row painted again in
     *  idle): Settings' categories and Global's rows at the four heights, FakeText and NoisyText faces — after each staging,
     *  notches and their composes mark no row. */
    @Test
    fun aComposeOfRowsUnchangedMarksNone_K12S3b(): Unit = virtualTest {
        for ((name, text) in listOf<Pair<String, wm.damage.core.text.TextRasterizer>>("FakeText" to FakeText(), "NoisyText" to NoisyText())) {
            val r = Rig(text = text)
            try {
                r.up()
                r.open("settings")
                suspend fun read(what: String, down: Int) {
                    for (h in listOf(288, 352, 416, 480)) {
                        r.shell.updateSettings { it.copy(heightMode = h) }
                        r.done("$name $h $what"); r.windowBound("$name $h $what")
                        val m0 = r.onLoop { r.shell.windowListBinding.composeMarks }
                        notch(r, CfwModes.EV_UPROLL, "$name $h $what: a notch down")
                        notch(r, if (down > 1) CfwModes.EV_UPROLL else CfwModes.EV_DOWNROLL, "$name $h $what: another")
                        assertEquals(m0, r.onLoop { r.shell.windowListBinding.composeMarks }, "$name $h $what: the composes marked no row")
                    }
                }
                read("the categories", 1)
                r.fire(CfwModes.EV_TAP)
                r.until("$name: Global's rows") { r.onLoop { r.shell.slot0ForTest() == "window" && r.shell.windowBoundForTest().first?.count?.let { it > 10 } == true } }
                r.done("$name Global")
                read("Global", 2)
            } finally { r.close() }
        }
    }

    /** Main's staging kept across a window of another height (decisions CX): Main → a window at 480 (Global's height is 352)
     *  → Main writes no staging of Main's and binds the same staging and mark again (the riding LIST, shift 0). Without:
     *  Main's staging dropped while the window is in front ("Main's layout changed") and staged whole on the way back. */
    @Test
    fun mainsStagingIsKeptAcrossAWindowOfAnotherHeight_K12S3b(): Unit = virtualTest {
        val tall = Win("tw", "Tall").also { it.height = 480 }
        val r = Rig(extra = listOf(tall))
        try {
            r.up()
            mainBound(r, "the start")
            val ms = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            val mark = assertNotNull(r.onLoop { r.shell.mainBoundForTest().first }).mark
            val wireMark = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[0].mark }
            val (bytes0, n0) = r.onLoop { r.shell.mainBinding.stagedBytes to r.shell.mainBinding.stagings }
            val mainLayout = r.onLoop { r.shell.layout }
            r.open("tw")
            assertTrue(r.onLoop { r.shell.layout } != mainLayout, "the tall window has a layout of its own")
            delay(1_000); r.done("the tall window in front")
            val kept = r.onLoop { r.shell.mainBinding.staging } === ms
            val at = r.right.size
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            mainBound(r, "back on Main")
            val (bytes1, n1) = r.onLoop { r.shell.mainBinding.stagedBytes to r.shell.mainBinding.stagings }
            val writes = r.right.drop(at).filter { r.cacheWrite(it) }
            println("K12S3b return to Main from a window of another height: Main staged ${n1 - n0} time(s), ${bytes1 - bytes0} B; " +
                "RIGHT's cache writes after the return ${writes.size} message(s), ${writes.sumOf { it.size }} B (measured on the model)")
            assertTrue(kept, "Main's staging kept while the tall window is in front: ${r.notes("mainstage").takeLast(3)}")
            assertEquals(n0, n1, "no staging of Main's on the way back")
            assertEquals(bytes0, bytes1)
            assertTrue(r.onLoop { r.shell.mainBinding.staging } === ms && r.onLoop { r.shell.mainBoundForTest().first }?.mark == mark, "the same staging and mark")
            assertTrue(r.notes("mainstage").none { it.startsWith("dropped") }, "${r.notes("mainstage")}")
            val back = r.since(at).firstOrNull { ss -> ss.any { r.isSetOf(it, 0) } }
            assertNotNull(back, "Main's SETs on the return")
            assertTrue(back.filter { r.isListOf(it, 0) }.all { r.u16(it, 7) == 0 && (it[11].toInt() and 0xFF) == wireMark },
                "no new LIST: the glasses hold the staging (only the riding one, shift 0, mark $wireMark)")
        } finally { r.close() }
    }

    /** The other side (decisions CX): a Global height change while a window of its own height is in front changes Main's
     *  own layout and not the shell's — Main's staging is dropped then, and staged again for the new height on the way
     *  back. */
    @Test
    fun aGlobalHeightChangeUnderAWindowStillReStagesMain_K12S3b(): Unit = virtualTest {
        val tall = Win("tw", "Tall").also { it.height = 480 }
        val r = Rig(extra = listOf(tall))
        try {
            r.up()
            mainBound(r, "the start")
            val ms = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            val n0 = r.onLoop { r.shell.mainBinding.stagings }
            r.open("tw")
            val winLayout = r.onLoop { r.shell.layout }
            r.shell.updateSettings { it.copy(heightMode = 416) }
            r.until("Main's staging dropped") { r.notes("mainstage").any { it.startsWith("dropped — Main's layout changed") } }
            r.done("416 under the tall window")
            assertEquals(winLayout, r.onLoop { r.shell.layout }, "the shell's layout is the window's own still")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            mainBound(r, "back on Main at 416")
            val ms2 = assertNotNull(r.onLoop { r.shell.mainBinding.staging })
            assertTrue(ms2 !== ms && ms2.layout == r.onLoop { r.shell.layout }, "a new staging for Main's new layout")
            assertEquals(n0 + 1, r.onLoop { r.shell.mainBinding.stagings }, "one staging on the way back")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ K1-2 stage 3b: the first review of 3a (decisions CY)

    /** Finding A: a window's title is no part of its list's key — a notice in the title, and its end, drop nothing: the list
     *  stays bound with the same staging and mark. Without: unbound, dropped and staged again at each title change. */
    @Test
    fun aTitleNoticeKeepsTheListBound_K12S3b(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 12, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val mark = r.list().mark
            val n0 = r.onLoop { r.shell.windowListBinding.stagings }
            for (t in listOf("moved 3 files", "")) {
                win.notice = t
                r.onLoop { r.shell.services.requestRender(win) }
                delay(500); r.done("the title '$t'")
                assertEquals("window", r.onLoop { r.shell.slot0ForTest() }, "bound under the title '$t'")
            }
            r.windowBound("still bound")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms && r.list().mark == mark, "the same staging and mark")
            assertEquals(n0, r.onLoop { r.shell.windowListBinding.stagings }, "no staging")
            assertTrue(r.notes("liststage").none { it.startsWith("dropped") }, "${r.notes("liststage")}")
            notch(r, CfwModes.EV_UPROLL, "a notch after the notice")
        } finally { r.close() }
    }

    /** P2F (the first review of P2, finding 1): a menu opened by a tap over the bound window list at stage 5, then
     *  cancelled, keeps the list's staging and its mark — the rows dimmed under the menu are no reading of the list.
     *  Watched: the compare run on the dimmed rows (the unfixed tree: every visible row "draws otherwise", and the poll
     *  dropped the staging for a new one). P4aF (b 6): so does a confirm that asks twice — open, its second step, the act —
     *  green on `9fba16df` (no pin of the stage had a list bound under its box). */
    @Test
    fun aMenuOverTheBoundWindowListKeepsItsStaging_P2F(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 12, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val mark = r.list().mark
            val n0 = r.onLoop { r.shell.windowListBinding.stagings }
            win.onTap = { r.shell.services.openMenu(wm.damage.core.shell.MenuSurface.Spec("actions",
                listOf(wm.damage.core.shell.MenuSurface.Item("Open"), wm.damage.core.shell.MenuSurface.Item("Delete")), onCommit = {}), win) }
            r.fire(CfwModes.EV_TAP)
            r.until("the menu up") { r.onLoop { r.shell.menuIsOpen } }
            r.done("the menu")
            assertTrue(r.onLoop { r.shell.menuDimForTest() != null }, "the dim is up behind the menu")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("the menu cancelled") { r.onLoop { !r.shell.menuIsOpen } }
            r.done("the menu cancelled")
            r.windowBound("after the menu")
            var acts = 0
            win.onTap = { r.shell.services.openConfirm(wm.damage.core.app.Confirm("Delete it?", "It goes, and what is in it", "Delete", double = true), win) { acts++ } }
            for (last in listOf(EvenHubMsg.EV_DOUBLE_CLICK to 0, EvenHubMsg.EV_CLICK to 1)) {
                r.fire(CfwModes.EV_TAP)
                r.until("the confirm up") { r.onLoop { r.shell.menuConfirm != null } }
                r.done("the confirm")
                r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.done("onto the act")
                r.shell.postGesture(EvenHubMsg.EV_CLICK)
                r.until("the second step") { r.onLoop { r.shell.menuConfirm?.second == true && r.shell.menuCursor == 0 } }
                r.done("the second step")
                r.shell.postGesture(EvenHubMsg.EV_SCROLL_BOTTOM); r.done("onto the act, again")
                r.shell.postGesture(last.first)
                r.until("the confirm closed") { r.onLoop { !r.shell.menuIsOpen } }
                r.done("the confirm closed")
                assertEquals(last.second, r.onLoop { acts }, "closed, then the second act: ${last.first}")
                r.windowBound("after the confirm")
            }
            assertTrue(r.notes("liststage").none { it.startsWith("dropped") }, "no drop: ${r.notes("liststage")}")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms && r.list().mark == mark, "the same staging and mark: ${r.notes("liststage")}")
            assertEquals(n0, r.onLoop { r.shell.windowListBinding.stagings }, "no staging: ${r.notes("liststage")}")
        } finally { r.close() }
    }

    /** Finding A's other side: a different list under the same key — every row on screen drawing otherwise (Files' sibling
     *  folder of one size) — is a new staging with a new mark, not a re-stage of each row 5 s apart. */
    @Test
    fun everyRowOnScreenChangedIsANewStaging_K12S3b(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 12, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val mark = r.list().mark
            win.order = IntArray(12) { it + 3 }
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("a new staging", 10_000) { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms } } }
            r.windowBound("the other list")
            assertTrue(r.list().mark != mark, "a new mark")
            assertTrue(r.notes("liststage").any { it.startsWith("dropped — every row on screen draws otherwise") }, "${r.notes("liststage")}")
            assertTrue(r.notes("liststage").none { "re-staged" in it }, "no row re-staged: ${r.notes("liststage")}")
            notch(r, CfwModes.EV_UPROLL, "a notch on the new staging")
        } finally { r.close() }
    }

    /** Decisions DF (the focused read's finding 1): a live list — every row on screen drawing otherwise at each refresh, as
     *  Torrents' downloading rows show their speed — is dropped and staged anew the first time (another list under the
     *  same key looks the same), and the second time, the same view with no other staged between, keeps its staging and
     *  its mark: the rows go one at a time. Without: a whole new staging (and a new mark) at every refresh. */
    @Test
    fun aLiveListIsStagedAnewOnceThenKeptRowByRow_K12S4a(): Unit = virtualTest {
        val win = Win("lw", "Listy", n = 12, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("lw")
            r.windowBound("Listy")
            val ms0 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            win.order = IntArray(12) { it + 3 }
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("a new staging the first time", 10_000) { r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms0 } } }
            r.windowBound("after the first refresh")
            val ms1 = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val wireMark = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[1].mark }
            val drops = r.notes("liststage").count { it.startsWith("dropped — every row on screen draws otherwise") }
            assertEquals(1, drops, "dropped once: ${r.notes("liststage")}")
            val restaged = r.notes("liststage").count { "re-staged" in it }
            win.order = IntArray(12) { it + 6 }                             // every row on screen draws otherwise again
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("a row re-staged, or a new staging", 20_000) { r.notes("liststage").count { "re-staged" in it } > restaged ||
                r.onLoop { r.shell.windowListBinding.staging.let { it != null && it !== ms1 } } }
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1, "the staging kept the second time: ${r.notes("liststage").takeLast(3)}")
            assertEquals(drops, r.notes("liststage").count { it.startsWith("dropped — every row on screen draws otherwise") }, "no second drop")
            assertTrue(r.notes("liststage").count { "re-staged" in it } > restaged, "the rows go one at a time")
            assertEquals(wireMark, synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[1].mark }, "the mark on the glasses kept")
        } finally { r.close() }
    }

    /** Finding B: a notice over a bound window list inside the wait of an adopted notch cuts nothing — the held cells wait
     *  for the motion's end and the shell sends no CLOSE of its own, as over Main (AW.3). `Scroll length` 600 ms, so the
     *  notice comes up inside the motion. Without: a CLOSE ahead of the notice's frame, the motion cut short. */
    @Test
    fun aNoticeOverABoundWindowListInsideTheWaitCutsNothing_K12S3b(): Unit = virtualTest {
        val r = Rig(tweak = { it.copy(scrollLength = 600, frames = 0) })
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            r.fire(CfwModes.EV_UPROLL)
            r.until("adopted") { r.row() == 1 }
            assertTrue(r.onLoop { r.shell.comp.deferring }, "the held cells wait for the motion's end")
            r.shell.postNotice(wm.damage.core.shell.Notifications.Notice("TEST · a", "t", "a notice over the window list", "12:00"))
            r.until("the notice up") { r.onLoop { r.shell.notificationsUpForTest() } }
            assertTrue(r.onLoop { r.shell.comp.deferring }, "the held cells still wait under a notice")
            r.settle("the motion's end")
            assertTrue(r.notes("local").none { "adopted motion closed ahead of its frame" in it }, "the shell cut nothing: ${r.notes("local").takeLast(3)}")
            r.assertOracle("after the notice")
        } finally { r.close() }
    }

    /** Finding C: a slot-0 body whose report was not heard, once a window's list has been staged, is credited to no list —
     *  never to Main's measured window (pin 14's class through the lost-report door). Without: its step joins Main's window
     *  and raises Main's period. */
    @Test
    fun aSlot0BodyWithNoReportHeardMovesNoPeriod_K12S3b(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val (mw0, p0, t) = r.onLoop { Triple(r.shell.stepWindowsForTest().first, r.shell.periodInForceForTest(), r.shell.mainBinding.staging!!.t) }
            r.onLoop { r.shell.localBodyForTest(wm.damage.core.transport.TransportEvent.LocalBody(ListStaging.SLOT, 0x7ABC,
                wm.damage.core.wire.DamageMsg.OUTCOME_DREW, null, drawn = t.toLong(), folded = 0L, endCrc = 1L, stepUs = 60_000L)) }
            r.done("the body read")
            assertEquals(mw0, r.onLoop { r.shell.stepWindowsForTest().first }, "Main's measured window unchanged")
            assertEquals(p0, r.onLoop { r.shell.periodInForceForTest() }, "Main's period unchanged")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ K1-2 stage 4a: the paint under a transition

    /** Main's cursor stepped to [row] by local notches, each to its motion's end; then Main bound with nothing in hand. */
    private suspend fun mainTo(r: Rig, row: Int) {
        repeat(r.rows.size + r.extra.size + 1) {
            val at0 = r.onLoop { r.shell.mainBoundForTest().second }
            if (at0 == row) return@repeat
            r.fire(CfwModes.EV_UPROLL)
            r.until("Main's row ${at0 + 1}") { r.onLoop { r.shell.mainBoundForTest().second } == at0 + 1 }
            delay(r.onLoop { r.shell.motionMsForTest() } + r.q() + 200); r.settle("Main at row ${at0 + 1}")
        }
        assertEquals(row, r.onLoop { r.shell.mainBoundForTest().second }, "Main's cursor on row $row")
        mainBound(r, "Main on row $row")
    }

    /**
     * Decisions DE (the second review's finding 2): a window list of more rows than the window form takes (70 at 352: its
     * strip past a record's 2,048 px) is refused before any row is painted — reached by a Select from Main with the run
     * held in its frame phase, it is refused under the run with no paint in hand — and, refused for its row count, it is
     * not painted or tried again when every row it draws changes. Without: its 70 rows are painted (under the run as well,
     * by stage 4a's lift) before the count refuses them, and painted whole again at each change of its visible rows.
     */
    @Test
    fun aListRefusedForItsRowCountPaintsNoRow_K12S4a(): Unit = virtualTest {
        val win = Win("nw", "Long", n = 70, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            mainTo(r, r.rows.size)                                          // the long window's row (after w0..w3)
            r.shell.transitionHoldInHalfForTest = true
            r.fire(CfwModes.EV_TAP)
            r.until("the long window in front, its run held") { r.onLoop { r.shell.currentWindowId() == "nw" && r.shell.transitionPhaseForTest() == "FRAME" } }
            r.until("refused, or its rows painted, with the run held", maxMs = 20_000) { r.onLoop {
                r.shell.windowListRefusalsForTest() >= 1 || r.shell.windowListPaintForTest()?.let { it.first == it.second } == true } }
            val s = r.onLoop { Triple(r.shell.transitionPhaseForTest(), r.shell.windowListRefusalsForTest(), r.shell.windowListPaintForTest()) }
            assertEquals("FRAME", s.first, "the run still held")
            assertEquals(1, s.second, "refused under the run for its row count: ${r.notes("liststage").takeLast(2)}")
            assertEquals(null, s.third, "no row of it painted: ${s.third}")
            val refusal = r.notes("liststage").filter { "cannot be staged" in it }
            assertTrue(refusal.size == 1 && "taller than a record" in refusal[0], "one note, the row count's: $refusal")
            r.shell.transitionHoldInHalfForTest = false; r.shell.postIdleTick()
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.done("the long window in front")
            for (k in 1..2) { r.onLoop { r.shell.services.requestRender(win) }; delay(200); r.done("compose $k") }
            win.order = IntArray(70) { it + 3 }                            // every row draws otherwise
            r.onLoop { r.shell.services.requestRender(win) }
            delay(500); r.done("its rows changed")
            assertEquals(1, r.onLoop { r.shell.windowListRefusalsForTest() }, "not tried again when its rows change")
            assertEquals(null, r.onLoop { r.shell.windowListPaintForTest() }, "and nothing painted")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound")
        } finally { r.shell.transitionHoldInHalfForTest = false; r.close() }
    }

    /** The run's end on the wire, as RIGHT took it: the index (from [from]) of the flush of CLOSEs alone naming the out half's
     *  slot (2) the phone sends at the run's end (RIGHT's in-half body; both slots at the deadline) — after the act's out
     *  PLAY — or null before it has come. What follows the run is
     *  sent after it (one image lane, call order), so a cut there does not race the post-run pumps as a read of
     *  `right.size` after the loop's end does (a staging painted under the run is laid out and written within a turn). */
    private fun runEndOnWire(r: Rig, from: Int): Int? {
        val imgs = r.right.toList()
        val out = (from until imgs.size).firstOrNull { i -> r.subs(imgs[i]).any { r.isSub(it, 26, CfwModes.MOTION_PLAY) && it[2].toInt() == 2 } } ?: return null
        return (out + 1 until imgs.size).firstOrNull { i -> r.subs(imgs[i]).let { ss -> ss.isNotEmpty() && ss.all { r.isSub(it, 26, CfwModes.MOTION_CLOSE) } && ss.any { it[2].toInt() == 2 } } }
    }

    /** The run's end on the wire, waited for (it follows the loop's end by a send). */
    private suspend fun runEnd(r: Rig, from: Int): Int {
        r.until("the run's CLOSE of slot 2 on RIGHT") { runEndOnWire(r, from) != null }
        return runEndOnWire(r, from)!!
    }

    /** The cache spans (byte offsets, end exclusive) a mode-19 or mode-25 image writes; empty for any other image. */
    private fun writtenSpans(img: ByteArray): List<IntRange> {
        val list = when (img[0].toInt() and 0x7F) {
            19 -> img.copyOfRange(1, img.size)
            CfwModes.ZWRITE_MODE -> wm.damage.core.gfx.Zl.inflate(img.copyOfRange(1, img.size), CfwModes.ZWRITE_MAX)
            else -> return emptyList()
        }
        val out = ArrayList<IntRange>()
        var i = 0
        while (i + 4 <= list.size) {
            val off4 = (list[i].toInt() and 0xFF) or ((list[i + 1].toInt() and 0xFF) shl 8)
            val n = (list[i + 2].toInt() and 0xFF) or ((list[i + 3].toInt() and 0xFF) shl 8)
            out += off4 * 4 until off4 * 4 + n
            i += 4 + n
        }
        return out
    }

    /** The window list's last `staged —` note's paint clause: rows, ms, rows painted under a transition. */
    private fun paintClause(r: Rig): Triple<Int, Double, Int> {
        val note = r.notes("liststage").last { it.startsWith("staged") }
        val m = assertNotNull(Regex("its (\\d+) rows painted in ([\\d.]+) ms, one a loop turn, (\\d+) under a transition").find(note), note)
        return Triple(m.groupValues[1].toInt(), m.groupValues[2].toDouble(), m.groupValues[3].toInt())
    }

    /** RIGHT's subs in images [from] until [to] that bind the ARRIVING list 1: any SET of list 1, and a LIST of list 1 with a
     *  mark other than [oldMark] — the leaving staging's riding LIST (shift 0, its own mark, decisions U.1) goes with the
     *  act's answers in the out half's batch and writes nothing. */
    private fun arrivingList1(r: Rig, from: Int, to: Int, oldMark: Int): List<String> =
        r.right.toList().subList(from, to).flatMap { r.subs(it) }.filter { r.isSetOf(it, 1) || (r.isListOf(it, 1) && (it[11].toInt() and 0xFF) != oldMark) }
            .map { s -> s.take(12).joinToString(",") { "${it.toInt() and 0xFF}" } }

    /** The leaving list's mark as RIGHT holds it. */
    private fun wireMark1(r: Rig): Int = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).lists[1].mark }

    /** Nothing of the arriving list 1 in RIGHT's images [from] until [to] ([arrivingList1]), and no cache write meeting
     *  [span] (its records). */
    private fun noWriteOfList1(r: Rig, from: Int, to: Int, span: IntRange, oldMark: Int, what: String) {
        assertEquals(emptyList(), arrivingList1(r, from, to, oldMark), "$what: no SET of list 1 and no LIST of a new staging")
        val met = r.right.toList().subList(from, to).flatMap { writtenSpans(it) }.filter { it.first < span.last + 1 && span.first < it.last + 1 }
        assertTrue(met.isEmpty(), "$what: no cache write meets list 1's records at $span: $met")
    }

    /** LO-1: the journal's notes in order — (time, kind, detail). */
    private fun journalNotes(r: Rig): List<Triple<Long, String, String>> = if (!Files.exists(r.journal)) emptyList() else Files.readAllLines(r.journal)
        .filter { "\"ev\":\"note\"" in it }
        .map { Triple(it.substringAfter("\"t\":").substringBefore(",").toLong(), it.substringAfter("\"kind\":\"").substringBefore("\""), it.substringAfter("\"detail\":\"").substringBefore("\"")) }

    /** LO-1: while [on] holds, every cache write RIGHT takes is checked, before the model applies it, against each open
     *  instance's two read ranges on both lenses (`FIRMWARE.md` §5.6: its program's span and its capture — the meeting
     *  that closes an instance); the writes that met one. */
    private fun watchMeets(r: Rig, on: () -> Boolean): MutableList<String> {
        val met = java.util.concurrent.CopyOnWriteArrayList<String>()
        r.onImage = { img ->
            val ws = writtenSpans(img)
            if (ws.isNotEmpty() && on()) synchronized(r.sim) {
                for (a in Arm.entries) for ((i, o) in r.sim.motionForTest(a).slots.withIndex()) if (o != null) for (w in ws) {
                    val s = wm.damage.core.sim.MotionSim.Span(w.first, w.last + 1)
                    if (s.meets(o.prog.first) || o.cap?.meets(s) == true) met += "slot $i on $a: a write at $w meets ${o.prog.first} / ${o.cap}"
                }
            }
        }
        return met
    }

    /** LO-1: RIGHT's in-half body note after [from] notes — (its time, drawn, folded). */
    private fun inHalfBody(r: Rig, from: Int): Triple<Long, Int, Int> {
        val n = journalNotes(r).drop(from).first { it.second == "transition" && it.third.startsWith("in half's last step drawn on RIGHT") }
        val m = assertNotNull(Regex("\\((\\d+) drawn, (\\d+) folded\\)").find(n.third), n.third)
        return Triple(n.first, m.groupValues[1].toInt(), m.groupValues[2].toInt())
    }

    /**
     * LO-1 (decisions GC 1–3; `FIRMWARE.md` §7.11): a Select from the bound categories into Global with the run held in its
     * frame phase (its PLAY-AFTER held back) — under a path effect Global's rows are painted, laid out and its base records
     * written and counted while the run is in hand, and nothing of list 1 is bound in it: no LIST or SET of list 1 and no
     * offer while the run is held. No write in the run meets an open instance's read ranges. Once the run ends Global is
     * offered and bound with no row painted again and no staging made again. On the unfixed tree nothing is laid out
     * under the run (the wait for Global's staging counted under it runs out).
     */
    @Test
    fun theArrivingLevelIsWrittenUnderAHeldRunAndBoundOnlyAfterIt_LO1(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val stagings = r.onLoop { r.shell.windowListBinding.stagings }
            val oldMark = wireMark1(r)
            val at = r.right.size
            val inRun = java.util.concurrent.atomic.AtomicBoolean(false)
            val met = watchMeets(r) { inRun.get() }
            r.shell.transitionHoldInHalfForTest = true
            inRun.set(true)
            r.fire(CfwModes.EV_TAP)
            r.until("a transition in hand") { r.onLoop { r.shell.transitionPhaseForTest() } != null }
            r.until("Global's staging counted with the run held", maxMs = 20_000) {
                r.onLoop { r.shell.transitionPhaseForTest() == "FRAME" && r.shell.windowListBinding.staging != null && r.shell.windowListBinding.counted }
            }
            delay(400)                                                      // idle turns with the run still held
            val held = r.onLoop { Triple(r.shell.transitionPhaseForTest(), r.shell.windowListBinding.staging, r.shell.windowBoundForTest().first) }
            assertEquals("FRAME", held.first, "the run still held in its frame phase")
            val ms = assertNotNull(held.second)
            assertEquals(null, held.third, "no offer of the window list while the run is held")
            val heldTo = r.right.size
            assertEquals(emptyList(), arrivingList1(r, at, heldTo, oldMark), "no LIST or SET of the arriving list 1 while the run is held")
            val listWrites = r.right.toList().subList(at, heldTo).filter { r.cacheWrite(it) && writtenSpans(it).any { w -> w.first < ms.end && ms.start < w.last + 1 } }
            assertTrue(listWrites.isNotEmpty(), "Global's base records written under the run")
            r.shell.transitionHoldInHalfForTest = false; r.shell.postIdleTick()
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            val runTo = runEnd(r, at)
            inRun.set(false)
            assertEquals(emptyList(), met, "no write in the run met an open instance's read ranges")
            assertEquals(emptyList(), arrivingList1(r, at, runTo, oldMark), "no LIST or SET of the arriving list 1 before the run's end")
            r.done("Global"); r.windowBound("Global, after the run")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms, "the staging made under the run is the one bound")
            assertEquals(stagings + 1, r.onLoop { r.shell.windowListBinding.stagings }, "one staging, of Global")
            val (n, _, under) = paintClause(r)
            assertEquals(n, under, "every row painted under the run")
            val inRunAll = r.right.toList().subList(at, runTo).filter { r.cacheWrite(it) }
            println("LO1 held run (FakeText, the PC; modeled): cache writes from the Select to the run's end ${inRunAll.size}, ${inRunAll.sumOf { it.size }} B; " +
                "of them list 1's ${listWrites.size}, ${listWrites.sumOf { it.size }} B at ${ms.start}..${ms.end}")
            notch(r, CfwModes.EV_UPROLL, "a notch on Global")
        } finally { r.shell.transitionHoldInHalfForTest = false; r.close() }
    }

    /**
     * LO-1 (decisions GC 2): a Select from the bound categories into Global, the run unheld — Global is staged and counted
     * inside the run and offered by the first pump after its end: the first `liststage` note after RIGHT's in-half body is
     * `offered —` (on the unfixed tree it is `staged —`: the layout follows the run's end). No LIST or SET of list 1 before
     * the run's end; no write in the run meets an open instance's read ranges. Prints the run's end → offered and the in
     * half's drawn and folded steps (modeled; compared with the unfixed tree's in the report).
     */
    @Test
    fun aNewLevelIsOfferedAtTheFirstPumpAfterTheRun_LO1(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val oldMark = wireMark1(r)
            val at = r.right.size
            val from = journalNotes(r).size
            val inRun = java.util.concurrent.atomic.AtomicBoolean(true)
            val met = watchMeets(r) { inRun.get() }
            r.fire(CfwModes.EV_TAP)
            r.until("a transition in hand") { r.onLoop { r.shell.transitionPhaseForTest() } != null }
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            val runTo = runEnd(r, at)
            inRun.set(false)
            r.done("Global"); r.windowBound("Global, after the run")
            val (bodyT, drawn, folded) = inHalfBody(r, from)
            val notes = journalNotes(r).drop(from)
            val body = notes.indexOfFirst { it.second == "transition" && it.third.startsWith("in half's last step drawn on RIGHT") }
            val next = notes.drop(body + 1).first { it.second == "liststage" }
            val offered = notes.drop(body + 1).first { it.second == "liststage" && it.third.startsWith("offered") }
            println("LO1 unheld run (FakeText, the PC; modeled): the run's end → offered ${offered.first - bodyT} ms; the in half $drawn drawn, $folded folded; " +
                "the first liststage note after the run's end: ${next.third.take(60)}")
            assertTrue(next.third.startsWith("offered"), "offered at the first pump after the run's end, staged and counted inside it: ${next.third}")
            assertEquals(emptyList(), arrivingList1(r, at, runTo, oldMark), "no LIST or SET of the arriving list 1 before the run's end")
            assertEquals(emptyList(), met, "no write in the run met an open instance's read ranges")
            notch(r, CfwModes.EV_UPROLL, "a notch on Global")
        } finally { r.close() }
    }

    /**
     * LO-1 (decisions GC 5): a list's base records go back to back and ONE count reading judges them all, launched at the
     * last one's ack — from the window list's `staged —` note to its `offered —` note one `stage` note proves records,
     * and it proves every base record. On the unfixed tree a reading goes between the strip and the programs (two notes
     * of one record each), the strip's ack being the first idle turn with no record in pieces.
     */
    @Test
    fun aListsBaseRecordsAreCountedByOneReadingAtTheLastAck_LO1(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val from = journalNotes(r).size
            r.fire(CfwModes.EV_TAP)
            r.until("a transition in hand") { r.onLoop { r.shell.transitionPhaseForTest() } != null }
            r.done("Global"); r.windowBound("Global, after the run")
            val base = r.onLoop { r.shell.windowListBinding.records.size }
            val notes = journalNotes(r).drop(from)
            val staged = notes.indexOfLast { it.second == "liststage" && it.third.startsWith("staged") }
            val offered = notes.indexOfLast { it.second == "liststage" && it.third.startsWith("offered") }
            assertTrue(staged in 0 until offered, "staged, then offered: ${notes.filter { it.second == "liststage" }.map { it.third.take(40) }}")
            val proofs = notes.subList(staged, offered).filter { it.second == "stage" && Regex("proved \\d+ record").containsMatchIn(it.third) }.map { it.third }
            println("LO1 count readings between staged and offered (the PC; modeled): ${proofs.size} — $proofs; base records $base")
            assertTrue(base >= 2, "a staging of two base records or more: $base")
            assertEquals(1, proofs.size, "one reading proves the staging: $proofs")
            assertTrue(Regex("proved $base record").containsMatchIn(proofs.single()), "it proves every base record ($base): $proofs")
        } finally { r.close() }
    }

    /**
     * LO-1 (decisions GC 1; C3 DM-T's hold, D6): under a glyph run (Encode in every tier) the arriving list is painted only —
     * nothing of Global is laid out or written while the run is in hand: its records wait for the run's end and the one
     * in-half period after it (`cacheWritesHeld`, which every writer reads); it is staged and bound after.
     */
    @Test
    fun aGlyphRunHoldsTheArrivingListToItsEnd_LO1(): Unit = virtualTest {
        val r = Rig(tweak = { s -> wm.damage.core.motion.Transitions.Tier.entries.fold(s) { a, t -> a.withTier(t, effects = listOf("encode")) } })
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val stagings = r.onLoop { r.shell.windowListBinding.stagings }
            val at = r.right.size
            val from = journalNotes(r).size
            r.fire(CfwModes.EV_TAP)
            r.until("a transition in hand") { r.onLoop { r.shell.transitionPhaseForTest() } != null }
            val laidOut = ArrayList<String>()
            r.until("the run ended", maxMs = 20_000) {
                val s = r.onLoop { r.shell.transitionPhaseForTest() to r.shell.windowListBinding.stagings }
                if (s.first != null && s.second != stagings) laidOut += "${s.first}: ${s.second}"
                s.first == null
            }
            val runTo = runEnd(r, at)
            assertTrue(journalNotes(r).drop(from).any { it.second == "transition" && Regex("^owed: \\S+ Encode ").containsMatchIn(it.third) }, "an Encode run: ${journalNotes(r).drop(from).filter { it.second == "transition" }.map { it.third.take(60) }}")
            assertEquals(emptyList(), laidOut, "nothing laid out while the glyph run is in hand")
            r.done("Global"); r.windowBound("Global, after the run")
            val ms = assertNotNull(r.onLoop { r.shell.windowListBinding.staging })
            val met = r.right.toList().subList(at, runTo).flatMap { writtenSpans(it) }.filter { it.first < ms.end && ms.start < it.last + 1 }
            assertEquals(emptyList(), met, "no write of Global's records before the run's end")
        } finally { r.close() }
    }

    /**
     * Pin 11, act (i) (decisions DA (c) 1; the K1-2 spec §5.3, §8): a Select from the bound categories into a new level
     * (Global), and a notch while RIGHT's in half draws. The out half's batch CLEARed entries 3–5 and nothing of list 1 is
     * SET in the run, so the ring event matches no entry on the glasses: the model takes the stock path (`FIRMWARE.md`
     * §6.2 step 3) — no 115 at all, its S unchanged — and the phone applies the notch as today (Global's row moves, its
     * repaint held to the in half's next step or LAND). After the run Global is staged from rows painted under it (the
     * paint advanced by the run's end), bound at the moved row, and the next notch is local.
     */
    @Test
    fun aNotchInTheInHalfOfASelectIntoANewLevelGoesAsToday_K12S4a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            val oldMark = wireMark1(r)
            val at = r.right.size
            r.fire(CfwModes.EV_TAP)
            r.until("RIGHT's in half drawing") { r.onLoop { r.shell.transitionPhaseForTest() } == "IN" &&
                synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[3]?.let { it.drawing && it.d >= 1 } == true } }
            val applied = r.notes("applied").size
            assertEquals(emptyList(), r.entriesOn(Arm.RIGHT, 1), "no entry of list 1 held on RIGHT in the in half")
            val seq = synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).seq }
            val row0 = r.onLoop { r.shell.focusedRowForTest() }
            assertEquals(seq, r.fire(CfwModes.EV_UPROLL), "the notch matched no entry: the stock path, no S taken")
            r.until("the notch applied as today") { r.onLoop { r.shell.focusedRowForTest() } == row0 + 1 }
            assertTrue(synchronized(r.sim) { Arm.entries.all { r.sim.motionForTest(it).slots[3] != null } }, "the in half's slot was not emptied under the notch")
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            val runTo = runEnd(r, at)
            assertEquals(applied, r.notes("applied").size, "no report of the notch: ${r.notes("applied").drop(applied)}")
            assertEquals(emptyList(), arrivingList1(r, at, runTo, oldMark), "no SET of list 1 and no LIST of a new staging in the run")
            r.done("Global"); r.windowBound("Global, after the run")
            assertTrue(r.notes("liststage").count { it.startsWith("staged") } > staged, "the new level staged after the run")
            val (n, _, under) = paintClause(r)
            assertTrue(under >= 1, "the paint advanced by the run's end: $under of $n rows painted under it")
            println("K12S4a pin 11 (i): $under of $n rows of Global painted under the run (the model; FakeText)")
            assertEquals(row0 + 1, r.row(), "Global bound at the moved row")
            r.assertOracle("Global after the run")
            notch(r, CfwModes.EV_UPROLL, "a notch on Global after the run")
        } finally { r.close() }
    }

    /**
     * Pin 11, act (ii) (decisions DA (c) 1; the K1-2 spec §5.3, X2M0 B3's case for list 1): Settings → Main → a Select of
     * Settings from Main — an arrival at the kept staging. Its SETs ride the held frame, so list 1 is bound on RIGHT while
     * the in half draws; a notch then is refused 19 on RIGHT (the in half's owner in the fire's close set, §7.3) and applied
     * as today; both halves land whole; the staging and its mark are kept; the next notch is local.
     */
    @Test
    fun aNotchInTheInHalfOfAnArrivalAtAKeptStagingIsRefused19AndAppliedAsToday_K12S4a(): Unit = virtualTest {
        val r = Rig()
        try {
            r.up()
            r.open("settings")
            r.windowBound("Settings")
            val ms1 = r.onLoop { r.shell.windowListBinding.staging }
            val mark = r.list().mark
            val staged = r.notes("liststage").count { it.startsWith("staged") }
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            mainBound(r, "back on Main")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1, "the window list's staging kept while Main is in front")
            mainTo(r, r.rows.size)                                          // Settings is Main's last row
            r.fire(CfwModes.EV_TAP)
            r.until("RIGHT's in half drawing") { r.onLoop { r.shell.transitionPhaseForTest() } == "IN" &&
                synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[3]?.let { it.drawing && it.d >= 1 } == true } }
            r.until("list 1 bound on RIGHT, or the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null ||
                synchronized(r.sim) { r.sim.bindForTest(Arm.RIGHT).entries.filterNotNull().count { it.list == 1 && !it.tap } == 2 } }
            assertTrue(r.onLoop { r.shell.transitionPhaseForTest() } == "IN" && synchronized(r.sim) { r.sim.motionForTest(Arm.RIGHT).slots[3]?.drawing == true },
                "list 1's SETs rode the held frame: bound on RIGHT while the in half draws")
            val applied = r.notes("applied").size
            val row0 = r.onLoop { r.shell.focusedRowForTest() }
            r.fire(CfwModes.EV_UPROLL)
            r.until("the notch applied as today") { r.onLoop { r.shell.focusedRowForTest() } == row0 + 1 }
            r.until("RIGHT's report of the notch in the journal") { r.notes("applied").size > applied }
            r.notes("applied").drop(applied).let { a -> assertTrue(a.size == 1 && a[0].contains("refused (fire-over-owner)") && " list 1 " in a[0],
                "RIGHT refused the fire on list 1 19 under the in half's owner: $a") }
            assertTrue(synchronized(r.sim) { Arm.entries.all { r.sim.motionForTest(it).slots[3] != null } }, "the in half's slot was not emptied under the notch")
            r.until("both lenses' in halves landed whole") { synchronized(r.sim) { Arm.entries.all { r.sim.motionForTest(it).slots[3]?.let { s -> !s.drawing && s.d == s.T } == true } } }
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            r.done("Settings"); r.windowBound("Settings, after the run")
            assertTrue(r.onLoop { r.shell.windowListBinding.staging } === ms1 && r.list().mark == mark, "the same staging and mark")
            assertEquals(staged, r.notes("liststage").count { it.startsWith("staged") }, "no staging of the window list")
            assertEquals(row0 + 1, r.row(), "list 1 at the moved row")
            r.assertOracle("Settings after the run")
            notch(r, CfwModes.EV_UPROLL, "a notch on Settings after the run")
        } finally { r.close() }
    }

    // ------------------------------------------------------------------ K1-2 stage 4i

    /** What of Main's list 0 RIGHT took in images [from] until [to], one line each: a LIST or SET naming list 0 (its first
     *  12 bytes), a cache write meeting [span] (Main's region). "#i" is the image's index in [Rig.right]. */
    private fun list0Traffic(r: Rig, from: Int, to: Int, span: IntRange): List<String> = (from until to).flatMap { i ->
        val img = r.right[i]
        r.subs(img).filter { r.isSetOf(it, 0) || r.isListOf(it, 0) }
            .map { s -> "#$i ${if (r.isSetOf(s, 0)) "SET" else "LIST"} " + s.take(12).joinToString(",") { "${it.toInt() and 0xFF}" } } +
            writtenSpans(img).filter { it.first <= span.last && span.first <= it.last }.map { "#$i mode-${img[0].toInt() and 0x7F} write ${it.first}..${it.last + 1}" }
    }

    /** RIGHT's image-lane refusal record (`FIRMWARE.md` §4, fields 23–25): seen/mode/reason/seq. */
    private fun refRecord(c: GlassFirmwareSim.LensCtx) = "${c.refSeen}/${c.refMode}/${c.refReason}/${c.refSeq}"

    /** LO-1 V2 reader b (E3's release, decisions GC 5): no transition (every tier None); the switcher opened between two of
     *  Global's base records — RIGHT's and LEFT's answers held (`StartRig.onNotify`, handed late by `deliver`) from the first
     *  record's write until the wheel is open. The window list's lane writes nothing under the open wheel, so the count is
     *  read with the wheel open: a record proved while the next is still WANTED. With the switcher clause cut no reading goes. */
    @Test
    fun aReadingGoesWhenTheSwitcherOpensBetweenTwoBaseRecords_LO1V2(): Unit = virtualTest {
        val r = Rig(tweak = { s -> wm.damage.core.motion.Transitions.Tier.entries.fold(s) { a, t -> a.withTier(t, effects = emptyList()) } })
        val hold = java.util.concurrent.atomic.AtomicBoolean(false)
        val held = java.util.concurrent.CopyOnWriteArrayList<Pair<Arm, ByteArray>>()
        try {
            r.up(); r.open("settings"); r.windowBound("Settings")
            val ms0 = r.onLoop { r.shell.windowListBinding.staging }
            r.t.onNotify = { a, p -> synchronized(held) { if (hold.get()) { held += a to p; null } else p } }
            r.onImage = { img -> r.shell.windowListBinding.staging?.takeIf { it !== ms0 }?.let { ms ->
                if (r.cacheWrite(img) && writtenSpans(img).any { it.first < ms.end && ms.start < it.last + 1 }) hold.set(true) } }
            r.fire(CfwModes.EV_TAP)
            r.until("Global's first base record written, the answers held") { hold.get() }
            r.onImage = null
            for (g in listOf(EvenHubMsg.EV_RING_LONG_PRESS, EvenHubMsg.EV_RING_LONG_PRESS_RELEASE, EvenHubMsg.EV_DOUBLE_CLICK)) r.shell.postGesture(g)
            r.until("the switcher open") { r.shell.switcherIsOpen }
            val before = r.onLoop { r.shell.windowListBinding.records.map { it.state.name } }
            synchronized(held) { hold.set(false); for ((a, p) in held) r.t.deliver(a, p) }   // atomic with the hold: no late answer is left out
            // the wait decides on the asserted predicate in one on-loop evaluation, and its failure carries the state (C3-LO1FR §3)
            var s: Triple<Boolean, List<String>, Boolean>? = null
            try {
                r.until("the reading went with the wheel open, between Global's base records", maxMs = 10_000) {
                    s = r.onLoop { Triple(r.shell.switcherIsOpen, r.shell.windowListBinding.records.map { it.state.name }, r.shell.wheelBoundForTest().first != null) }
                    s!!.first && "WANTED" in s!!.second && "PROVEN" in s!!.second }
            } catch (e: AssertionError) {
                throw AssertionError("${e.message}; last (switcher open, Global's records, wheel offered) $s; held ${held.size}; stage ${r.notes("stage").takeLast(4)}", e)
            }
            println("LO1V2 E3 pin (the rig; modeled): held ${held.size} answers; Global's records before the release $before, at the reading ${s!!.second}; " +
                "wheel offered ${s!!.third}; stage notes ${r.notes("stage").takeLast(3)}")
        } finally { r.close() }
    }

    /** LO-1 V2 reader b, for GG 1: no transition (every tier None); a window opened from Main after another — the switcher's
     *  order changes, so the wheel's block (placed and counted at Main) is kept current for it. No write into the wheel's
     *  block from the open until the window list's first LIST (its offer's flush): the first notch after an open waits for
     *  no wheel write. */
    @Test
    fun theWheelWaitsForTheWindowListAfterAnOpen_LO1V2(): Unit = virtualTest {
        val r = Rig(tweak = { s -> wm.damage.core.motion.Transitions.Tier.entries.fold(s) { a, t -> a.withTier(t, effects = emptyList()) } })
        try {
            r.up(); r.open("w1")
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("Main again") { r.onLoop { r.shell.currentWindowId() } == null }
            r.done("Main again")
            val wheel = r.onLoop { assertNotNull(r.shell.wheelBlockForTest(), "the wheel's block placed at Main"); r.shell.wheelBaseForTest() until r.shell.mainRegionForTest().last + 1 }
            val at = r.right.size
            r.onLoop { r.shell.services.openWindow("settings", null) }
            r.until("Settings in front") { r.onLoop { r.shell.currentWindowId() } == "settings" }
            r.done("Settings"); r.windowBound("Settings")
            val imgs = r.right.toList().drop(at)
            val wheelAt = imgs.indices.filter { i -> r.cacheWrite(imgs[i]) && writtenSpans(imgs[i]).any { w -> w.first <= wheel.last && wheel.first <= w.last } }
            val listAt = imgs.indexOfFirst { img -> r.subs(img).any { r.isListOf(it, 1) } }
            println("LO1V2 GG1 pin (the rig; modeled): wheel span $wheel; images from the open ${imgs.size}; wheel writes at $wheelAt; first LIST of list 1 at $listAt")
            assertTrue(wheelAt.isNotEmpty(), "the scene: the wheel's block written after the open (the switcher's order changed)")
            assertTrue(listAt >= 0 && wheelAt.first() > listAt, "no wheel write before the window list's offer: wheel writes at $wheelAt, LIST at $listAt")
        } finally { r.close() }
    }

    /**
     * K1-2 stage 4i, item 1 (decisions DK 2; 4a's finding 2): a session started on a window — Main is staged only while it
     * is in front, so it has no staging — then Back to Main with the run held in its frame phase: Main's staging is not held
     * when it arrives. Under the run Main's lane only paints, as the window list's does (`FIRMWARE.md` §7.11, one rule for
     * both lanes): Main's rows painted whole, nothing laid out, and nothing of list 0 on RIGHT from the act to the run's end
     * — no write into Main's region, no LIST and no SET of list 0, no entry of it held. After the run Main is staged once,
     * from those rows, counted and bound; belief equals both lenses and the next notch is local. Prints what of list 0 went
     * on RIGHT with the run held, and what the model answered to each (the reproduction). Without the rule: laid out,
     * written, counted and SET inside the run.
     */
    @Test
    fun mainArrivingWithNoStagingUnderABackIsPaintedUnderTheRunAndWrittenOnlyAfterIt_K12S4i(): Unit = virtualTest {
        val r = Rig(startOn = "w0")
        val answers = java.util.concurrent.ConcurrentHashMap<Int, MutableList<String>>()
        val refBefore = java.util.concurrent.ConcurrentHashMap<Int, String>()
        val readings = java.util.concurrent.CopyOnWriteArrayList<String>()
        r.sim.attachListener(object : GlassFirmwareSim.SimDiag {
            override fun event(kind: String, detail: String) {
                if (kind == "bind" && detail.startsWith("RIGHT ")) answers.computeIfAbsent(r.right.size - 1) { java.util.concurrent.CopyOnWriteArrayList() } += detail.removePrefix("RIGHT ")
            }
            override fun notify(arm: Arm, packet: ByteArray) {}
            override fun panelChanged(arm: Arm) {}
        })
        r.onImage = { _ -> refBefore[r.right.size] = refRecord(r.sim.right) }
        r.t.onNotify = { a, p -> if (a == Arm.RIGHT) StartRig.telemetry(p)?.let { readings += "after #${r.right.size - 1}: cache generation ${it.cacheGen}" }; p }
        class Held(val phase: String?, val paint: Triple<Int, Int, Int>?, val laid: String?, val counted: Boolean, val slot0: String?)
        try {
            r.up()
            assertEquals("w0", r.onLoop { r.shell.currentWindowId() }, "the session started on a window")
            assertEquals(null, r.onLoop { r.shell.mainBinding.staging }, "Main not staged while a window is in front")
            val stagings = r.onLoop { r.shell.mainBinding.stagings }
            val span = r.onLoop { r.shell.mainRegionForTest() }
            val at = r.right.size
            val readings0 = readings.size
            val notes0 = r.notes("mainstage").size
            r.shell.transitionHoldInHalfForTest = true
            r.shell.postGesture(EvenHubMsg.EV_DOUBLE_CLICK)
            r.until("Main in front, its run held") { r.onLoop { r.shell.currentWindowId() == null && r.shell.transitionPhaseForTest() == "FRAME" } }
            r.until("Main's rows painted whole, or laid out, with the run held", maxMs = 20_000) { r.onLoop {
                r.shell.mainBinding.staging != null || r.shell.mainPaintForTest()?.let { it.first == it.second } == true } }
            // idle turns with the run held — long enough for a lane that writes under a run to write, be counted and bound
            var turns = 0
            while (turns++ < 30 && !r.onLoop { r.shell.mainBinding.counted && r.shell.slot0ForTest() == "main" && r.shell.mainBoundForTest().first != null }) delay(100)
            delay(300)
            val held = r.onLoop { Held(r.shell.transitionPhaseForTest(), r.shell.mainPaintForTest(), r.shell.mainBinding.staging?.let { "${it.start}..${it.end}" },
                r.shell.mainBinding.counted, r.shell.slot0ForTest()) }
            val heldTo = r.right.size
            val traffic = list0Traffic(r, at, heldTo, span)
            val entries0 = r.entriesOn(Arm.RIGHT, 0)
            val now = synchronized(r.sim) { refRecord(r.sim.right) }
            println("K12S4i item 1 (the model; FakeText), the run held in its frame phase: phase ${held.phase}; Main's paint (painted, rows, under a run) ${held.paint}; " +
                "laid out ${held.laid ?: "no"}; counted ${held.counted}; slot 0 ${held.slot0}; RIGHT's entries of list 0 $entries0; Main's region $span; " +
                "count readings answered from the act: ${readings.drop(readings0)}; list 0 on RIGHT from the act (#$at..#${heldTo - 1}):" +
                traffic.joinToString("") { line -> val i = line.substringAfter("#").substringBefore(" ").toInt()
                    "\n  $line -> model: ${answers[i] ?: "no mode-27 answer"}; refusal record ${refBefore[i]} -> ${refBefore[i + 1] ?: now}" })
            assertEquals("FRAME", held.phase, "the run still held in its frame phase")
            assertEquals(null, held.laid, "nothing of Main laid out under the run")
            val p = assertNotNull(held.paint, "Main's paint in hand")
            assertTrue(p.first == p.second && p.third == p.second, "every row of Main painted under the run: $p")
            assertEquals(emptyList(), traffic, "nothing of list 0 on RIGHT while the run is held")
            assertEquals(emptyList(), entries0, "no entry of list 0 held on RIGHT under the run")
            r.shell.transitionHoldInHalfForTest = false; r.shell.postIdleTick()
            r.until("the run ended") { r.onLoop { r.shell.transitionPhaseForTest() } == null }
            val runTo = runEnd(r, at)
            mainBound(r, "Main after the run")
            val m = r.notes("mainstage").drop(notes0)
            assertTrue(m.none { "atlas goes first" in it && "(under a transition)" !in it }, "no row of Main painted again after the run: $m")
            assertTrue(m.any { "atlas goes first" in it && "(under a transition)" in it }, "the scene: Main's rows met an atlas miss under the run: $m")
            assertEquals(emptyList(), list0Traffic(r, at, runTo, span), "nothing of list 0 from the act to the run's end")
            assertEquals(stagings + 1, r.onLoop { r.shell.mainBinding.stagings }, "one staging of Main, after the run")
            assertEquals(p.second, r.onLoop { r.shell.mainBinding.staging?.rows }, "laid out from the rows painted under the run")
            r.assertOracle("Main after the run")
            val row0 = r.onLoop { r.shell.mainBoundForTest().second }
            assertTrue(row0 + 1 < p.second, "Main's cursor ($row0) has a row below it")
            val at2 = r.right.size
            mainTo(r, row0 + 1)
            assertTrue(r.since(at2).any { ss -> ss.any { r.isSub(it, 26, 3) } }, "the notch played on the glasses and was COMMITted (local)")
            r.assertOracle("a notch on Main after the run")
        } finally { r.shell.transitionHoldInHalfForTest = false; r.close() }
    }

    /**
     * K1-2 stage 4i, item 2 (decisions DK 3; 4a's finding 3): a window list whose rows 10–19 (off screen) draw noise in runs
     * of one pixel — strip rows the segment padding cannot pad (it adds bytes by splitting runs; a run of one pixel has none
     * to give). The staging is refused at its layout with one note naming the padding — no `pump-error` — and the list is
     * drawn by the phone as today (unbound; belief equals both lenses). Not tried again while what it draws is the same;
     * tried again (refused, no second note) when its rows on screen draw otherwise; bound once the noise is gone and they
     * change again. Without: a NullPointerException in the pump at every layout, the list painted whole between them.
     */
    @Test
    fun aStripRowThatCannotBePaddedIsRefusedWithItsNote_K12S4i(): Unit = virtualTest {
        val win = Win("nw", "Noise", n = 20, list = true).also { it.ink1 = 10 until 20 }
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("nw")
            r.until("refused", maxMs = 20_000) { r.onLoop { r.shell.windowListRefusalsForTest() } >= 1 }
            r.done("refused")
            for (k in 1..2) { r.onLoop { r.shell.services.requestRender(win) }; delay(200); r.done("compose $k") }
            assertEquals(emptyList(), r.notes("pump-error"), "no fault in the pump")
            val refusal = r.notes("liststage").filter { "cannot be staged" in it }
            println("K12S4i item 2 (the model): $refusal")
            assertTrue(refusal.size == 1 && "cannot be padded" in refusal[0], "one note, the padding's: $refusal")
            assertEquals(1, r.onLoop { r.shell.windowListRefusalsForTest() }, "not tried again while what it draws is the same")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound: the phone draws it")
            r.assertOracle("the list as the phone draws it")
            win.order = IntArray(20) { it + 3 }                            // its rows on screen draw otherwise
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("tried again on the content change", 20_000) { r.onLoop { r.shell.windowListRefusalsForTest() } == 2 }
            r.done("refused again")
            assertEquals(1, r.notes("liststage").count { "cannot be staged" in it }, "still one note: ${r.notes("liststage").takeLast(3)}")
            win.ink1 = IntRange.EMPTY; win.order = IntArray(20) { it + 5 }   // the noise gone, its rows on screen changed again
            r.onLoop { r.shell.services.requestRender(win) }
            r.windowBound("bound once its rows can be padded")
            assertEquals(emptyList(), r.notes("pump-error"), "no fault in the pump")
            r.assertOracle("bound")
        } finally { r.close() }
    }

    /** Item 2's class, the re-stage (`ListStaging.restage`'s tail laid out again): a bound window list whose row 1 (on
     *  screen) starts drawing noise in one-pixel runs — the strip's tail cannot be padded. The staging is dropped with the
     *  reason, and the next is refused at its layout with the padding's note — no `pump-error`; the list drawn by the phone
     *  as today. Without: a NullPointerException in the pump at every turn, the row marked again each time. */
    @Test
    fun aRowThatTurnsToOnePixelNoiseIsDroppedAndRefusedWithItsNote_K12S4i(): Unit = virtualTest {
        val win = Win("nw", "Noise", n = 20, list = true)
        val r = Rig(extra = listOf(win))
        try {
            r.up()
            r.open("nw")
            r.windowBound("the list bound")
            win.ink1 = 1..1
            r.onLoop { r.shell.services.requestRender(win) }
            r.until("refused after its drop", 20_000) { r.onLoop { r.shell.windowListRefusalsForTest() } >= 1 }
            r.done("refused")
            val notes = r.notes("liststage")
            println("K12S4i item 2, the re-stage (the model): ${notes.takeLast(3)}")
            assertEquals(emptyList(), r.notes("pump-error"), "no fault in the pump")
            assertTrue(notes.any { it.startsWith("dropped") && "cannot be padded" in it }, "dropped with the reason: ${notes.takeLast(3)}")
            assertEquals(1, notes.count { "cannot be staged" in it && "cannot be padded" in it }, "refused once, the padding's note: ${notes.takeLast(3)}")
            assertEquals(null, r.onLoop { r.shell.slot0ForTest() }, "unbound: the phone draws it")
            r.assertOracle("the list as the phone draws it")
        } finally { r.close() }
    }

    /** The rig's read on the loop ([RigTime.onLoop]): a throw inside its block comes back to the test as itself, the block
     *  run once in a turn of the loop, and the loop takes no fault of its own for it. */
    @Test
    fun aThrowInAReadOnTheLoopComesBackWithItsMessage(): Unit = virtualTest { upThen { aThrowComesBack(it) } }

    @Test
    fun aThrowInAReadOnTheLoopComesBackWithItsMessage_realTime(): Unit = runBlocking { upThen { aThrowComesBack(it) } }

    /** The rig's read on the loop after the shell has stopped: answered at once, where no loop is left to take it; on the
     *  stepped clock no time passes. */
    @Test
    fun aReadAfterTheShellHasStoppedIsAnsweredAtOnce(): Unit = virtualTest { upThen { aStoppedShellAnswers(it) } }

    @Test
    fun aReadAfterTheShellHasStoppedIsAnsweredAtOnce_realTime(): Unit = runBlocking { upThen { aStoppedShellAnswers(it) } }

    private suspend fun upThen(body: suspend (Rig) -> Unit) {
        val r = Rig()
        try { r.up(); body(r) } finally { r.close() }
    }

    private fun aThrowComesBack(r: Rig) {
        val errors = r.notes("error")
        var runs = 0
        var turn: String? = null
        val e = assertFailsWith<IllegalStateException> { r.onLoop<Unit> { runs++; turn = r.shell.turns.open()?.what(); error("the pin's throw") } }
        assertEquals("the pin's throw", e.message)
        assertEquals(1, runs, "the block ran once")
        assertNotNull(turn, "the block ran in a turn of the loop")
        assertEquals(errors, r.notes("error"), "the loop took no fault of its own")
    }

    private suspend fun aStoppedShellAnswers(r: Rig) {
        r.shell.stop()
        val t0 = r.vt.millis()
        assertEquals("answered", r.onLoop { "answered" })
        if (r.vt is VirtualTime) assertEquals(t0, r.vt.millis(), "answered at once: no time of the rig's clock passed")
    }
}
