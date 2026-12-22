package wm.damage.core.shell

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import wm.damage.core.geom.Rect
import wm.damage.core.gfx.Gray8
import wm.damage.core.gfx.IconKind
import wm.damage.core.gfx.IconPaint
import wm.damage.core.gfx.Level
import wm.damage.core.text.Face
import wm.damage.core.text.FontSpec
import wm.damage.core.text.TextRasterizer
import wm.damage.core.transport.LocalInputWords

/**
 * ⚙ Settings — Main's last list entry, scope = the window manager (§4.2).
 * Three levels (categories are DIRECTORIES: fifty rows in one list take too
 * long to scroll through):
 * the CATEGORY list ("Global", then one per app contributing rows via
 * [DamageWindow.appSettings]) → that category's rows → the ADJUST level
 * where scrolling a value previews LIVE (a comfortable disparity is picked
 * by looking, not from a number: `DESIGN.md` §4.2): tap keeps, double-tap
 * reverts, and double-tap climbs back out level by level. In
 * `Animations` alone one more list level sits between a category's rows and the
 * adjust level — a tier's row opens that tier's rows (its sub menu).
 */
class SettingsWindow(
    private val text: TextRasterizer,
    private val get: () -> ShellSettings,
    private val apply: (ShellSettings) -> Unit,
    /** Rows the HOST adds after the §4.2 table: the display
     *  target on the phone and the desktop. Read on every render. */
    private val host: () -> List<HostSetting> = { emptyList() },
    /** Per-app categories: (window name, its rows), read on every render. */
    private val apps: () -> List<Pair<String, List<HostSetting>>> = { emptyList() },
    /** `FIRMWARE.md` §6.3: `Local input`'s state in words, as the transport says it ([LocalInputWords]; "" before a session). */
    private val localInput: () -> String = { "" },
    /** `FIRMWARE.md` §6.8's lift: a tap on `Local input` while it is held back re-arms it. §7.9: it lifts the hold-back
     *  and keeps the stored stage — `probe local=rearm`. */
    private val localRearm: () -> Unit = {},
    /** The build reports DamageCaps bit 10 — `Taps` and `Local input` are shown only then (on
     *  any other firmware they would be rows that do nothing). */
    private val bindBuild: () -> Boolean = { true },
    /** Build ANIM (AV): the motion in force at the height in force, in words ("10 × 45 ms": steps × period), for `Frames`. */
    private val motionHint: () -> String = { "" },
    /** Ladder stage 5 is in force (DamageCaps bit 11, EFFECTS armed) — the transition tiers' rows
     *  are shown only then (anywhere else a Select, a Back and the clock are cuts, and the rows would do nothing). */
    private val effectsInForce: () -> Boolean = { false },
    /** The session's DamageCaps features: a transition tier's rows are the effects it offers there (§12.11). */
    private val effectFeatures: () -> Int = { 0 },
    /** What plays for the `Scroll effect` row's choice when it is not its own program ("as Slide" for
     *  Crush below stage 5, "height turn" for Flip), "" otherwise — the row keeps his choice and says it. */
    private val scrollPlays: () -> String = { "" },
    /** Where the `Trails` row does not draw while it is on and the build takes the decay ("not on Main": its
     *  version-1 pans, `FIRMWARE.md` §14.9), "" otherwise. */
    private val trailsWhere: () -> String = { "" },
    /** The build reports DamageCaps bit 13 — `Pulse` is shown only then, as `Taps` on bit 10. */
    private val pulseBuild: () -> Boolean = { false },
    /** Why `Pulse` sends nothing now ([PulseChain.WORDS]), "" while it does. */
    private val pulseWhy: () -> String = { "" },
) : DamageWindow("settings", "Settings", IconKind.SETTINGS) {

    private val fRow = FontSpec(Face.SYSTEM, 18)
    private val fRowB = FontSpec(Face.SYSTEM, 18, bold = true)
    private val fSmall = FontSpec(Face.SYSTEM, 13, bold = true)

    private val catModel = ListModel()
    private val model = ListModel()
    /** The cursor inside a tier's sub menu ([openSub]); [model] keeps the page's, so Back lands on the tier's row. */
    private val subModel = ListModel()
    /** Which category is open: −1 = the category list. */
    private var openCat = -1
    /** The tier row whose sub menu is open (one of the open category's rows), null = that category's own rows. */
    private var openSub: Entry? = null
    private var adjusting: Entry? = null
    private var revertTo: ShellSettings? = null
    /** Size relayouts + keyframes, so it is the one setting that must NOT
     *  apply per notch (§4.2): staged while adjusting, applied on tap.
     *  Heights only, always TOP-aligned. */
    private var stagedSize: Int? = null
    /** A host row stages its choice while adjusting and applies on tap, like
     *  Size: applying may restart the whole stack. */
    private var stagedHost: String? = null

    private inner class Entry(
        val name: String,
        val value: () -> String,
        val step: ((ShellSettings, Int) -> ShellSettings)?,
        val hostRow: HostSetting? = null,
        /** A row a tap acts on (no adjusting): `Local input`. */
        val tap: (() -> Unit)? = null,
        /** A tier's row on the `Animations` page — a tap opens these rows as one more list level. */
        val sub: List<Entry>? = null,
        /** Why the row does nothing now, said on the line under it: the value's cell is too short for it. "" = nothing to say. */
        val why: () -> String = { "" },
    )

    private inner class Cat(val name: String, val entries: List<Entry>)

    private val entries: List<Entry> = listOf(
        Entry("Brightness", { if (get().brightnessAuto) "auto" else "${get().brightness}%" }, { s, d ->
            // ONE ladder, auto at its foot: auto · 0 % · 5 % · … · 100 %. A
            // notch up from auto leaves it at the stored level; a notch down
            // from 0 % is auto again; nothing sits below auto, so a brightness
            // touched once on the glasses never stays manual for good
            when {
                s.brightnessAuto -> if (d > 0) s.copy(brightnessAuto = false) else s
                d < 0 && s.brightness <= 0 -> s.copy(brightnessAuto = true)
                else -> s.copy(brightness = (s.brightness + d * 5).coerceIn(0, 100))
            }
        }),
        Entry("Size", {
            val st = stagedSize
            if (st != null) "$st (tap)" else "${get().heightMode}"
        }, null),
        Entry("Depth", { "d=${get().depth}" }, { s, d ->
            // the 4 px ladder: 0/4/8/12/16 (§3.2)
            s.copy(depth = ((s.depth / 4 + d).coerceIn(0, 4)) * 4)
        }),
        // `POPOVER.md` §6: the widest a deck's box may be — 248 · 320 · 400 · 480 · 608
        Entry("Popover width", { "${get().popoverWidth}" }, { s, d ->
            val ws = ShellSettings.POPOVER_WIDTHS
            s.copy(popoverWidth = ws[(ws.indexOf(ShellSettings.nearestWidth(s.popoverWidth)) + d).coerceIn(0, ws.size - 1)])
        }),
        Entry("Presence", { if (get().presence == 0) "away at rest" else "dim at rest" }, { s, d ->
            s.copy(presence = (s.presence + d).coerceIn(0, 1))
        }),
        // §1.2: off = bare long-press is a no-op and the
        // §1.3 chord opens the switcher; switcher = the direct open
        Entry("Long-press", {
            if (get().longPress == ShellSettings.LongPress.OFF) "off (default)" else "switcher"
        }, { s, d ->
            s.copy(longPress = if (d > 0) ShellSettings.LongPress.SWITCHER else ShellSettings.LongPress.OFF)
        }),
        // `FIRMWARE.md` §6.3, §6.7: what a ring tap on a bound list does on the glasses — beside Long-press
        Entry("Taps", {
            val t = get().taps
            // why it has none: `Local input`, the row below
            t.word + if (localInput() != LocalInputWords.ON) " (no effect)" else if (t == wm.damage.core.local.Taps.REPORT) " (default)" else ""
        }, { s, d ->
            val ts = wm.damage.core.local.Taps.entries
            s.copy(taps = ts[(s.taps.ordinal + d).coerceIn(0, ts.size - 1)])
        }),
        // §6.3: its state in words; a tap re-arms it while it is held back (§6.8's lift). It changes nothing else.
        Entry("Local input", { LocalInputWords.value(localInput()).ifEmpty { "no session" } }, null, tap = { if (localHeld()) localRearm() },
            why = { LocalInputWords.why(localInput()) }),
        // `FIRMWARE.md` §8.9: the swell on the beat; whenever it is on and nothing is sent, the line under it says why
        Entry("Pulse", { get().pulse.word + if (get().pulse == PulseLook.OFF) " (default)" else if (pulseWhy().isNotEmpty()) " (idle)" else "" },
            { s, d -> s.copy(pulse = PulseLook.entries[(s.pulse.ordinal + d).coerceIn(0, PulseLook.entries.size - 1)]) },
            why = { if (get().pulse == PulseLook.OFF) "" else pulseWhy() }),
        // `Battery alert` has no row until its pulse exists.
        // Notification toggles live in each APP's category (`WINDOWS.md` §1);
        // Global keeps only the WM's own events
        Entry("Notify · Damage", { onOff(get().notifyDamage) }, { s, d -> s.copy(notifyDamage = d > 0) }),
        // the one shared notice-policy row (CONTRACT.md §7.3, §14 (b)): the bus watcher's notices and "home
        // unreachable" read it (QuietHours), and the notice record holds a normal notice raised inside it until
        // its end. Cycles like Keyboard.
        Entry("Quiet hours", { QuietHours.label(get().quietHours) }, { s, d ->
            val qs = ShellSettings.QUIET_HOURS
            s.copy(quietHours = qs[(qs.indexOf(s.quietHours).coerceAtLeast(0) + d).mod(qs.size)])
        }),
        // MUSIC.md verdict 21: the APK-wide switch for phone notifications
        // (errors go to the glasses and the log; the foreground one stays)
        Entry("Phone notifications", { onOff(get().phoneNotifications) }, { s, d -> s.copy(phoneNotifications = d > 0) }),
        // §4.8 the keyboard's layout
        Entry("Keyboard", { get().keyboardLayout }, { s, d ->
            val ks = ShellSettings.KEYBOARDS
            s.copy(keyboardLayout = ks[(ks.indexOf(s.keyboardLayout).coerceAtLeast(0) + d).mod(ks.size)])
        }),
    )

    /** The `Animations` category — a bound list's notch motion; shown with `Taps` on a
     *  build that reports local input (bit 10). `MOTION.md` §7: the Scroll tier's rows — `Scroll effect` (one, no
     *  randomness), `Scroll length`, `Scroll frames` (the stored key stays `frames`). The page reads in `MOTION.md` §7's
     *  tier order: Scroll, the transition tiers at stage 5, then Popups ([popupEntries]). */
    private val scrollEntries: List<Entry> = listOf(
        Entry("Scroll effect", {
            val id = get().scrollEffect
            (wm.damage.core.motion.ScrollEffect.byId(id) ?: wm.damage.core.motion.ScrollEffect.DEFAULT).word +
                scrollPlays().let { if (it.isEmpty()) "" else " ($it)" } + if (id == ShellSettings().scrollEffect) " (default)" else ""
        }, { s, d ->
            val es = ShellSettings.SCROLL_EFFECTS
            s.copy(scrollEffect = es[(es.indexOf(s.scrollEffect).coerceAtLeast(0) + d).mod(es.size)])
        }),
        Entry("Scroll length", { "${get().scrollLength} ms" + if (get().scrollLength == ShellSettings().scrollLength) " (default)" else "" }, { s, d ->
            val ls = ShellSettings.SCROLL_LENGTHS
            s.copy(scrollLength = ls[(ls.indexOf(s.scrollLength).coerceAtLeast(0) + d).coerceIn(0, ls.size - 1)])
        }),
        Entry("Scroll frames", {
            val f = get().frames
            // the default is Auto; "auto (19 × 16 ms) (default)" is wider than the cell
            (if (f == ShellSettings().frames) "default" else "$f") + motionHint().let { if (it.isEmpty()) "" else " ($it)" }
        }, { s, d ->
            val fs = ShellSettings.FRAME_COUNTS
            s.copy(frames = fs[(fs.indexOf(s.frames).coerceAtLeast(0) + d).coerceIn(0, fs.size - 1)])
        }),
        // `FIRMWARE.md` §14.9: one row, its default his; drawn on version-2 pans on a build with DamageCaps bit 20
        Entry("Trails", { get().scrollTrails.let { on -> onOff(on) + trailsWhere().let { if (on && it.isNotEmpty()) " ($it)" else "" } +
            if (on == ShellSettings().scrollTrails) " (default)" else "" } },
            { s, d -> s.copy(scrollTrails = d > 0) }),
    )

    /** The notice box's arrival (the timer stays 2.0 s); a notice picks among the styles that are on. The
     *  Popups tier, last on the page as `MOTION.md` §7 orders the tiers; every row says "(default)" at its default as
     *  Scroll's and the tiers' rows do. */
    private val popupEntries: List<Entry> = listOf(
        Entry("Popup length", { "${get().popupLength} ms" + if (get().popupLength == ShellSettings().popupLength) " (default)" else "" }, { s, d ->
            val ls = ShellSettings.SCROLL_LENGTHS
            s.copy(popupLength = ls[(ls.indexOf(s.popupLength).coerceAtLeast(0) + d).coerceIn(0, ls.size - 1)])
        }),
        Entry("Popup frames", { get().popupFrames.let { (if (it == 0) "auto" else "$it") + if (it == ShellSettings().popupFrames) " (default)" else "" } }, { s, d ->
            val fs = ShellSettings.FRAME_COUNTS
            s.copy(popupFrames = fs[(fs.indexOf(s.popupFrames).coerceAtLeast(0) + d).coerceIn(0, fs.size - 1)])
        }),
        Entry("Popup · Unfurl", { get().popupUnfurl.let { onOff(it) + if (it == ShellSettings().popupUnfurl) " (default)" else "" } }, { s, d -> s.copy(popupUnfurl = d > 0) }),
        Entry("Popup · Fade", { get().popupFade.let { onOff(it) + if (it == ShellSettings().popupFade) " (default)" else "" } }, { s, d -> s.copy(popupFade = d > 0) }),
        Entry("Popup · Slide", { get().popupSlide.let { onOff(it) + if (it == ShellSettings().popupSlide) " (default)" else "" } }, { s, d -> s.copy(popupSlide = d > 0) }),
    )

    /** `MOTION.md` §7: per transition tier its length, its frames (both halves) and one checkbox per
     *  effect — a random pick among the checked at each use, none checked = None. The
     *  tiers named as his plan names them ([wm.damage.core.motion.Transitions.Tier.title]); every row says "default" at
     *  its default as Scroll's rows do; `Frames` says what plays, both halves' steps × P (the frames give where the
     *  setting's would need a period outside 16..128 ticks, so the length always plays and `Length` says it alone). Each
     *  tier is one row of the page (between Scroll and Popups) and these rows are its sub menu. */
    private fun transitionTiers(): List<Entry> = effectFeatures().let { f ->
        tierRows?.takeIf { it.first == f }?.second ?: tierRowsFor(f).also { tierRows = f to it }
    }
    /** The tiers' rows for the features they were made for: kept while the session's features stand, so an open sub
     *  menu ([openSub], held by identity) stays open; made again when they change. */
    private var tierRows: Pair<Int, List<Entry>>? = null
    private fun tierRowsFor(features: Int): List<Entry> = wm.damage.core.motion.Transitions.Tier.entries.map { t ->
        val offered = wm.damage.core.motion.Transitions.offered(t, features)
        // the row reads what plays: the checked effects this session offers; checks of none it offers play the tier's default
        Entry(t.title, { val ids = get().effectsOf(t)
            checked(offered.filter { it.id in ids }.ifEmpty { if (ids.isEmpty()) emptyList() else wm.damage.core.motion.Transitions.defaultsOf(t) }.map { it.label })
        }, null, sub = listOf(
            Entry("${t.title} length", {
                val l = get().lengthOf(t)
                "$l ms" + if (l == ShellSettings().lengthOf(t)) " (default)" else ""
            }, { s, d ->
                val ls = ShellSettings.SCROLL_LENGTHS
                s.withTier(t, length = ls[(ls.indexOf(s.lengthOf(t)).coerceAtLeast(0) + d).coerceIn(0, ls.size - 1)])
            }),
            Entry("${t.title} frames", {
                val f = get().framesOf(t)
                val tm = wm.damage.core.motion.Transitions.timing(get().lengthOf(t), f)
                // under Auto each effect plays its own fit (`Transitions.timingFor`), so one figure would be wrong for most
                if (f == 0) "auto (per effect)"
                else (if (f == ShellSettings().framesOf(t)) "default" else "$f") + " (${2 * tm.steps} × ${"%.0f".format(tm.period * 1000.0 / 1024)} ms)"
            }, { s, d ->
                val fs = ShellSettings.TIER_FRAME_COUNTS
                s.withTier(t, frames = fs[(fs.indexOf(s.framesOf(t)).coerceAtLeast(0) + d).coerceIn(0, fs.size - 1)])
            }),
        ) + offered.map { e ->
            Entry("${t.title} · ${e.label}", {
                val on = e.id in get().effectsOf(t)
                onOff(on) + if (on == (e.id in ShellSettings().effectsOf(t))) " (default)" else ""
            }, { s, d ->
                s.withTier(t, effects = ShellSettings.tierEffects(t, if (d > 0) s.effectsOf(t) + e.id else s.effectsOf(t) - e.id))
            })
        })
    }

    /** A sub menu for each tier, rather than dozens of rows in one long list: the
     *  `Animations` page — one row per tier shown at this stage, in `MOTION.md` §7's order, its value what is set inside,
     *  a tap opening the tier's rows. A row added to a tier's list ([scrollEntries], [transitionTiers], [popupEntries]) is
     *  in that tier's sub menu; there is no second list. The one row of no tier is [switcherEntry], on the main page. */
    private val scrollTier = Entry("Scroll", {
        (wm.damage.core.motion.ScrollEffect.byId(get().scrollEffect) ?: wm.damage.core.motion.ScrollEffect.DEFAULT).word +
            if (get().scrollTrails) " · Trails" else ""
    }, null, sub = scrollEntries)
    private val popupTier = Entry("Popups", {
        checked(listOfNotNull("Unfurl".takeIf { get().popupUnfurl }, "Fade".takeIf { get().popupFade }, "Slide".takeIf { get().popupSlide }))
    }, null, sub = popupEntries)

    /** `Switcher` · Drum · None, on the main page after the tiers
     *  (the switcher is no tier); shown at ladder stage 5 only, as the transition tiers' rows. Its length and frames are the
     *  Scroll tier's. */
    private val switcherEntry = Entry("Switcher", {
        get().switcher.let { ShellSettings.switcherWord(it) + if (it == ShellSettings().switcher) " (default)" else "" }
    }, { s, d ->
        val ws = ShellSettings.SWITCHERS
        s.copy(switcher = ws[(ws.indexOf(s.switcher).coerceAtLeast(0) + d).coerceIn(0, ws.size - 1)])
    })

    /** The name a row is drawn with: inside a tier's sub menu (the title already names the tier) its [Entry.name] less the
     *  tier row's name, or that name without its plural "s" (Popups' "Popup"), and the separator after it — "Select ·
     *  Warp" reads "Warp", "Scroll effect" "Effect"; elsewhere the name. [Entry.name] itself stays: rows are found by it. */
    private fun label(e: Entry): String {
        val t = openSub?.name ?: return e.name
        val p = listOf(t, t.removeSuffix("s")).firstOrNull { e.name.startsWith("$it ") } ?: return e.name
        return e.name.removePrefix(p).trimStart(' ', '·').replaceFirstChar { it.uppercase() }
    }

    /** A checkbox tier's row value: the one effect checked, how many are, or None (nothing plays: it lands at once). */
    private fun checked(on: List<String>): String = when (on.size) { 0 -> "None"; 1 -> on[0]; else -> "${on.size} on" }

    /** The list level the shell's transitions read — the category list, a category's rows or a
     *  tier's sub menu; entering and leaving the adjust level changes one row, not the screen, so it is no level here. */
    internal fun listLevel(): Int = 1 + (if (openCat >= 0) 1 else 0) + (if (openSub != null) 1 else 0)

    /** Whether a tap on the cursor row changes the screen the transitions read ([listLevel]), read
     *  before the tap as [view]'s commit reads the row — a category and a tier's row (its sub menu) do, and a row's own
     *  action may (`Local input` changes nothing else, but an action is not judged here); a row that enters the adjust
     *  level, or has nothing to do, changes one row only. */
    internal fun tapChangesScreen(): Boolean {
        val es = entriesAt()                      // clamps a stale openCat and openSub first, as [view] does
        if (openCat < 0) return true
        val e = es.getOrNull((if (openSub != null) subModel else model).cursor) ?: return false
        return e.sub != null || e.tap != null
    }

    /** A Back while adjusting leaves the adjust level only ([back]) — the same screen for the transitions. */
    internal fun adjustingNow(): Boolean = adjusting != null

    private fun onOff(b: Boolean) = if (b) "on" else "off"

    private fun localHeld() = localInput().startsWith(LocalInputWords.HELD)

    private fun hostEntry(h: HostSetting) = Entry(h.name, {
        val st = stagedHost
        if (st != null && adjusting?.hostRow === h) "$st (tap)" else h.current()
    }, null, hostRow = h)

    /** The option a host row is SHOWING (staged while adjusting, else the
     *  current one) — what [HostSetting.optionFont] previews. */
    private fun shownOption(e: Entry): String? = e.hostRow?.let { h ->
        if (adjusting?.hostRow === h) stagedHost ?: h.current() else h.current()
    }

    private fun valueFont(e: Entry): FontSpec =
        e.hostRow?.optionFont?.let { of -> shownOption(e)?.let(of) } ?: fRow

    /** The directories: Global = the §4.2 rows + the host's
     *  rows, then one per app that contributes rows. */
    private fun cats(): List<Cat> {
        val out = ArrayList<Cat>()
        out.add(Cat("Global", entries.filter { (bindBuild() || it.name !in BIND_ROWS) && (pulseBuild() || it.name != "Pulse") } + host().map(::hostEntry)))
        if (bindBuild()) out.add(Cat("Animations", listOf(scrollTier) + (if (effectsInForce()) transitionTiers() else emptyList()) + popupTier +
            (if (effectsInForce()) listOf(switcherEntry) else emptyList())))
        for ((app, rows) in apps()) out.add(Cat(app, rows.map(::hostEntry)))
        return out
    }

    /** Test introspection: the Global category's row names as shown now. */
    internal fun globalRowNamesForTest(): List<String> = cats().first().entries.map { it.name }
    /** Test introspection: the categories' names, and one category's rows with their values as shown — with
     *  [tier], the rows of that tier's sub menu instead. */
    internal fun categoryNamesForTest(): List<String> = cats().map { it.name }
    internal fun rowsForTest(cat: String, tier: String? = null): List<Pair<String, String>> =
        cats().firstOrNull { it.name == cat }?.entries?.let { es -> if (tier == null) es else es.firstOrNull { it.name == tier }?.sub }
            ?.map { it.name to it.value() } ?: emptyList()

    /** Test introspection: the line under a Global row. */
    internal fun hintForTest(row: String): String = hint(cats().first().entries.first { it.name == row })

    /** The open category's rows; an out-of-range [openCat] (an app gone since
     *  the state was saved) drops back to the category list. */
    private fun pageAt(): List<Entry> {
        val cs = cats()
        if (openCat >= cs.size) openCat = -1
        return if (openCat < 0) emptyList() else cs[openCat].entries
    }

    /** The rows of the list shown: the open tier's sub menu, else the open category's rows. A tier no longer on the page
     *  (stage 5 no longer in force) drops back to the page. */
    private fun entriesAt(): List<Entry> {
        val page = pageAt()
        val s = openSub ?: return page
        if (s !in page) { openSub = null; return page }
        return s.sub!!
    }

    override fun view(): WindowView {
        entriesAt()                       // clamps a stale openCat and openSub first
        if (openCat < 0) return WindowView.ListView(
            catModel,
            rowCount = { cats().size },
            paintRow = { g, i, r, _ -> paintCatRow(g, i, r) },
            paintLens = { g, r, i -> paintCatLens(g, r, i) },
            onCommit = { i ->
                openCat = i
                openSub = null
                model.cursor = 0          // cursor rest on entry (§1.7)
            },
        )
        return WindowView.ListView(
            if (openSub != null) subModel else model,
            rowCount = { entriesAt().size },
            paintRow = { g, i, r, _ -> paintRow(g, i, r) },
            paintLens = { g, r, i -> paintLens(g, r, i) },
            onCommit = { i ->
                val e = entriesAt().getOrNull(i) ?: return@ListView
                // a tier's row opens its sub menu, the cursor at rest on its first row (§1.7)
                e.sub?.let { openSub = e; subModel.cursor = 0; return@ListView }
                e.tap?.let { it(); return@ListView }
                if (e.step != null || e.name == "Size" || e.hostRow != null) {
                    adjusting = e
                    revertTo = get()
                    if (e.name == "Size" && e.hostRow == null) stagedSize = get().heightMode
                    e.hostRow?.let { stagedHost = it.current() }
                }
            },
        )
    }

    /** The category [name]'s rows (any case) as a list view the `txbench` probe paints its cells from — read
     *  only (a commit does nothing), the open page and its cursor untouched; null for no such category. */
    internal fun categoryView(name: String): WindowView.ListView? {
        val es = cats().firstOrNull { it.name.equals(name, ignoreCase = true) }?.entries ?: return null
        return WindowView.ListView(ListModel(), rowCount = { es.size }, paintRow = { g, i, r, _ -> paintRow(g, i, r, es) },
            paintLens = { g, r, i -> paintLens(g, r, i, es) }, onCommit = {})
    }

    /** The categories' names, for the probe's refusal. */
    internal fun categoryNames(): List<String> = cats().map { it.name }

    /** `HOLDEM.md` §3: Main shows the window's ROOT.
     *  Settings has categories, so its root is the category list — leaving it
     *  inside "Music" because that is where it was last is the same surprise
     *  the rule exists to remove. */
    override fun onActivate(ctx: ShellServices, from: ActivationSource) {
        if (from != ActivationSource.MAIN) return
        clearAdjust()
        openCat = -1
        openSub = null
        catModel.cursor = 0
    }

    /** Drop any half-finished adjust. Shared by the MAIN entry and the
     *  `cat:` deep link so the two cannot drift apart: a STAGED value (Size,
     *  a host row) is simply cancelled, and a row that applies live per notch
     *  keeps what it last previewed — which is what "scroll changes it" means
     *  for Brightness (§4.2). */
    private fun clearAdjust() {
        adjusting = null
        revertTo = null
        stagedSize = null
        stagedHost = null
    }

    /** Does this row STAGE its value (apply on the tap) rather than preview it
     *  live per notch? The two callers that decide it — [onCommit]'s staging
     *  and [adjustStep] — read the same shape, so the hint reads it too rather
     *  than keeping a third copy that can drift. */
    private fun stages(e: Entry): Boolean = e.hostRow != null || e.name == "Size"

    /**
     * A deep link: `cat:<name>` opens one category directly, so a window
     * can offer "my settings" as a row and actually deliver them. Matched
     * case-insensitively against the directory (`Global`, `Reader`, `Games`…).
     * False when the category does not exist — the shell says so loudly and
     * Settings stays where it was.
     */
    override fun open(target: String): Boolean {
        val want = target.removePrefix("cat:").trim()
        if (want.isEmpty() || !target.startsWith("cat:")) return false
        val i = cats().indexOfFirst { it.name.equals(want, ignoreCase = true) }
        if (i < 0) return false
        clearAdjust()
        openCat = i
        openSub = null
        catModel.cursor = i
        model.cursor = 0
        return true
    }

    /** The category's name; in a tier's sub menu the category's and the tier's: "animations · close / back". */
    override fun title(): String {
        val c = (if (openCat < 0) null else cats().getOrNull(openCat))?.name?.lowercase() ?: return ""
        return openSub?.let { "$c · ${it.name.lowercase()}" } ?: c
    }

    /** While adjusting, scroll steps the live value (Size only STAGES — §4.2:
     *  it previews on settle, not per notch). Returns true when consumed. */
    fun onScrollAdjust(delta: Int): Boolean {
        val e = adjusting ?: return false
        e.hostRow?.let { h ->
            val opts = h.options()
            if (opts.isEmpty()) return true
            val i = opts.indexOf(stagedHost ?: h.current()).coerceAtLeast(0)
            stagedHost = opts[(i + delta).mod(opts.size)]
            return true
        }
        if (e.name == "Size") {
            // the four TOP-aligned heights: scroll walks the list
            val h = stagedSize ?: get().heightMode
            val i = ShellSettings.HEIGHTS.indexOf(h).coerceAtLeast(0)
            stagedSize = ShellSettings.HEIGHTS[(i + delta).coerceIn(0, ShellSettings.HEIGHTS.size - 1)]
            return true
        }
        val step = e.step ?: return false
        apply(step(get(), delta))
        return true
    }

    /** Tap while adjusting = keep (Size applies its staged value NOW — the one
     *  ~1.1 s relayout, on settle as designed). Returns true when consumed. */
    fun onTapAdjust(): Boolean {
        val e = adjusting ?: return false
        e.hostRow?.let { h ->
            val choice = stagedHost
            stagedHost = null
            adjusting = null
            revertTo = null
            if (choice != null && choice != h.current()) h.apply(choice)
            return true
        }
        if (e.name == "Size") {
            stagedSize?.let { h -> apply(get().copy(heightMode = h)) }
            stagedSize = null
        }
        adjusting = null
        revertTo = null
        return true
    }

    override fun back(): Boolean {
        val r = revertTo
        if (adjusting != null) {
            adjusting = null
            stagedSize = null
            stagedHost = null
            if (r != null) apply(r)      // double-tap reverts the live preview
            revertTo = null
            return true
        }
        if (openSub != null) {
            openSub = null               // back to the page, its cursor
            return true                  // still on the tier's row
        }
        if (openCat >= 0) {
            openCat = -1                 // climb out of the directory; the
            return true                  // category cursor stays where it was
        }
        return false
    }

    override fun levelDepth(): Int = listLevel() + (if (adjusting != null) 1 else 0)

    val isAdjusting: Boolean get() = adjusting != null

    /** The row being adjusted STAGES its value (Size, a host row: applied on the tap), so the
     *  shell composes the content after its notch; any other row's notch goes through [apply], whose repaint is the
     *  notch's one. Read before [onScrollAdjust] (a notch never changes which row is adjusted). */
    val adjustingStages: Boolean get() = adjusting?.let(::stages) == true

    private fun paintCatRow(g: Gray8, i: Int, r: Rect) {
        val c = cats().getOrNull(i) ?: return
        text.draw(g, r.x + 40, (r.y + 5) / 2 * 2, c.name, fRow, Level.BODY)
        drawRight(g, r.right - 24, (r.y + 8) / 2 * 2, "${settingsIn(c.entries)}", fSmall, Level.DIM)
    }

    private fun paintCatLens(g: Gray8, r: Rect, i: Int) {
        val c = cats().getOrNull(i) ?: return
        IconPaint.drawKind(g, IconKind.SETTINGS, r.x + 12, r.y + 10, 24, Level.HEAD)
        text.draw(g, r.x + 44, (r.y + 8) / 2 * 2, c.name, fRowB, Level.HEAD)
        text.draw(g, r.x + 44, Draw.lineBelow(text, fRowB, r.y + 8, r.y + 34) / 2 * 2,
            "${settingsIn(c.entries)} settings · tap to open", FontSpec(Face.SYSTEM, 14), Level.DIM)
    }

    /** The settings a list holds, a tier's row counting the rows of its sub menu: `Animations` says 37 at stage 5
     *  (the 36 of its tiers and `Switcher`). */
    private fun settingsIn(es: List<Entry>): Int = es.sumOf { it.sub?.size ?: 1 }

    private fun drawRight(g: Gray8, xRight: Int, y: Int, s: String, f: FontSpec, lv: Int) {
        text.draw(g, (xRight - text.measure(s, f)) / 4 * 4, y, s, f, lv)
    }

    private fun paintRow(g: Gray8, i: Int, r: Rect, es: List<Entry> = entriesAt()) {
        val e = es.getOrNull(i) ?: run {
            wm.damage.core.util.Log.w("settings", "row $i beyond ${es.size} entries — blank row"); return
        }
        // both columns are FITTED to their own cell: a row value is dynamic
        // (an Output device's product name, a host row's answer) and an
        // unbounded draw puts ink past the content rect the kit damages —
        // undamaged composed ink that shows up on the next keyframe out of
        // nowhere
        Draw.fit(g, text, r.x + 40, r.y + 7, Draw.dynamic(text, label(e), fSmall), Level.DIM, fSmall, 232)
        val vf = valueFont(e)
        Draw.fit(g, text, r.x + 280, r.y + 5, Draw.dynamic(text, e.value(), vf), Level.BODY, vf,
            r.right - 24 - (r.x + 280))
    }

    private fun paintLens(g: Gray8, r: Rect, i: Int, es: List<Entry> = entriesAt()) {
        val e = es.getOrNull(i) ?: return
        IconPaint.drawKind(g, IconKind.SETTINGS, r.x + 12, r.y + 10, 24, Level.HEAD)
        val name = label(e)
        text.draw(g, r.x + 44, (r.y + 8) / 2 * 2, name, fRowB, Level.HEAD)
        val vf = valueFont(e)
        // right-aligned while it fits beside the name; past that it is drawn
        // FROM the name's end with the drawn continuation mark, so it can
        // never walk left over the name or off the row (the Main lens shape)
        val v = Draw.dynamic(text, e.value(), vf)
        val nameEnd = r.x + 44 + text.measure(name, fRowB) + 16
        val vMax = r.right - 16 - nameEnd
        if (text.measure(v, vf) <= vMax) {
            text.draw(g, (r.right - 16 - text.measure(v, vf)) / 4 * 4, (r.y + 8) / 2 * 2, v, vf, Level.BODY)
        } else {
            Draw.fit(g, text, nameEnd, r.y + 8, v, Level.BODY, vf, vMax)
        }
        text.draw(g, r.x + 44, Draw.lineBelow(text, fRowB, r.y + 8, r.y + 34) / 2 * 2, hint(e), FontSpec(Face.SYSTEM, 14), Level.DIM)
    }

    /** The line under the row at the cursor: what a tap and a scroll do, and [Entry.why]. */
    private fun hint(e: Entry): String {
        val why = e.why()
        return when {
            // a tier's row opens a list, in a category's words
            e.sub != null -> "${e.sub.size} settings · tap to open"
            // `Local input` is not adjusted — a tap re-arms it only while it is held back
            e.tap != null -> if (localHeld()) "$why · tap re-arms" else why.ifEmpty { "state only" }
            // the reason takes the place of the other words: both are wider than the line
            why.isNotEmpty() -> (if (adjusting == null) "tap to adjust" else "tap keeps") + " · $why"
            adjusting == null -> "tap to adjust"
            // 🔴 a STAGED row does not move until the tap, so it must not claim
            // it does: "scroll adjusts live" over a Size the panel does not
            // show yet would describe a program that is not running. The
            // value carries "(tap)"; the hint agrees with it.
            stages(e) -> "scroll picks · tap applies · double-tap reverts"
            else -> "scroll adjusts live · tap keeps · double-tap reverts"
        }
    }

    private companion object {
        /** The two rows shown only on a build that reports bit 10. */
        val BIND_ROWS = setOf("Taps", "Local input")
    }

    override fun summary() = Summary("global · reader · …")

    override fun saveState(): JsonObject = buildJsonObject {
        put("catCursor", catModel.cursor)
        put("openCat", openCat)
        put("cursor", model.cursor)
        // the open tier by name, "" = none (a record without it reads none); by name, not place, since the page's
        // rows depend on the stage, which a restore at a start may not know yet
        put("openSub", openSub?.name ?: "")
        put("subCursor", subModel.cursor)
    }

    override fun restoreState(state: JsonObject) {
        val cs = cats()
        catModel.cursor = (state["catCursor"]?.jsonPrimitive?.int ?: 0).coerceIn(0, maxOf(0, cs.size - 1))
        openCat = (state["openCat"]?.jsonPrimitive?.int ?: -1).coerceIn(-1, cs.size - 1)
        val page = pageAt()
        model.cursor = (state["cursor"]?.jsonPrimitive?.int ?: 0).coerceIn(0, maxOf(0, page.size - 1))
        openSub = state["openSub"]?.jsonPrimitive?.contentOrNull?.let { n -> page.firstOrNull { it.name == n && it.sub != null } }
        subModel.cursor = (state["subCursor"]?.jsonPrimitive?.int ?: 0).coerceIn(0, maxOf(0, (openSub?.sub?.size ?: 1) - 1))
    }
}

/**
 * A Settings row the host supplies: [options] cycle while adjusting, the choice is staged, and [apply]
 * runs on the tap that keeps it — ON THE SHELL LOOP, so a host whose apply
 * restarts the stack must hand the work to its own thread and return.
 */
data class HostSetting(
    val name: String,
    /** A SUPPLIER: rows like Reader's "Reset progress" have
     *  options that only exist at adjust time (the opened books). */
    val options: () -> List<String>,
    val current: () -> String,
    val apply: (String) -> Unit,
    /** Font rows: the spec an OPTION previews in — each option drawn in
     *  its own font. Return raw=true specs so
     *  the live transforms cannot restyle the candidate. Null = row font. */
    val optionFont: ((String) -> FontSpec?)? = null,
) {
    constructor(name: String, options: List<String>, current: () -> String, apply: (String) -> Unit) :
        this(name, { options }, current, apply, null)
}
