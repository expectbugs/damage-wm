package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import wm.damage.core.content.ContentHostServer
import wm.damage.core.content.LocalContent
import wm.damage.core.replica.ReplicaServer
import wm.damage.core.comp.Journal
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellKeeper
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.LensPanels
import wm.damage.core.transport.RemoteTransportClient
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.util.InstanceLock
import wm.damage.core.util.Log
import wm.damage.core.util.UncaughtRecord
import wm.damage.core.windows.reader.ReaderWindow

/**
 * The PC program. Modes (`--transport`):
 *
 *   auto     THE DEFAULT — the DATA HOST (HANDOFF.md §19; build W, REPLAN.md
 *            §14): the PHONE SHELL drives; this process serves data (content
 *            host + the record + replica) and probes the phone's seam on a 5 s
 *            pacing for its status line. It never takes the glasses by itself:
 *            PC-direct BLE is a manual choice — `--transport ble`, the replica
 *            probe `drive=ble` (back with `drive=auto`) or the PC shell's
 *            Target row (StandbyPolicy)
 *   sim      the byte-exact firmware model in-process — the development
 *            environment (DESIGN.md §10.8)
 *   ble      PC-direct BLE over BlueZ only (laptop-direct with real glasses)
 *   remote   the phone's transport over the seam, this shell driving THROUGH
 *            it (`--remote HOST`) — the EXPLICIT dev override; daily operation
 *            never claims (§19.1)
 *
 * Whatever the mode: the 1x preview draws the transport's mirror with mouse
 * input, the browser replica is served on `replicaPort`, the content host
 * serves `booksDir` + tmux + the windows' lanes, and a session keeper restarts any running
 * session after every link end. Other entry points, one at a time:
 *
 *   --selfcheck · --snapshot [DIR] · --epub-check [DIR] · --music-check · --games-check [deep]
 *   --feed-check [DIR] [live] · --card-render [DIR] · --motion-check DIR · --local-check DIR · --popover-check DIR
 *   --film SHEET OUT [song= beats= books= lyrics= logo= cuts=]
 *   --host-only · --ble-info
 *   --devices · --approve CODE LEVEL · --deny CODE · --revoke ID   (client calls to the running service, S1-1 P6)
 *   --help | -h
 *
 * `--no-preview` runs any transport mode headless (no Swing, no X) — the
 * all-day OpenRC service mode (DAILY.md); views are the replicas.
 *
 * The argument list is read whole by [parseArgs] before anything starts
 * (0.64 T0, 2026-11-11). Until then a tool was picked by `"--flag" in args`
 * and every other list went to the shell, so `--help`, a mistyped tool flag
 * or `--version` started a second shell in `auto` with the preview on the
 * real data directory, beside the running service. Now a list that is not
 * understood prints one line naming the argument and [USAGE], and exits 2.
 * The flags are [CLI_FLAGS]. `CliTest` fails on a flag in that list with no
 * branch in [parseArgs] or no line in [USAGE], and on a flag in [USAGE] that
 * is not in the list; a branch for a flag the list does not name is refused
 * as unknown, so it cannot be reached before the other two exist.
 */
fun main(args: Array<String>) {
    val code = desktopMain(args)
    if (code != 0) kotlin.system.exitProcess(code)
}

/** [main] up to its exit status, which it hands back — the process ends once, in [main] (MUS-V1aF, review b 8: a tool's red
 *  run from a test is that test's failure, not the end of the test process). */
internal fun desktopMain(args: Array<String>): Int =
    // build S1-1 P6 (dec. A.6): a device command is a client of the RUNNING service on loopback — the config is read
    // for the content port and the data directory's local secret; nothing is started, bound or claimed
    runCli(args, System.out, System.err, client = { c ->
        val cfg = Config.load()
        wm.damage.core.app.DeviceCli.run(c.cmd, cfg.contentPort, Path.of(cfg.dataDir), System.out, System.err)
    }) { cli ->
        // build C1 (dec. A.15): the motion check runs before anything else here — before the config is read, so it
        // reads nothing under ~/.damage, and before any stack, so it binds no port; headless, so it opens no window
        if (cli is Cli.MotionCheck) {
            System.setProperty("java.awt.headless", "true")
            return@runCli MotionCheck.run(Path.of(cli.dir))
        }
        // build C2, stage DM2: the local check likewise — before the config and any stack, headless, DIR only
        if (cli is Cli.LocalCheck) {
            System.setProperty("java.awt.headless", "true")
            return@runCli LocalCheck.run(Path.of(cli.dir))
        }
        // POP P7: the popover check likewise — before the config and any stack, headless, DIR only
        if (cli is Cli.PopoverCheck) {
            System.setProperty("java.awt.headless", "true")
            return@runCli PopoverCheck.run(Path.of(cli.dir))
        }
        // FILM F1: the film likewise — before the config and any stack, headless; it reads only what its arguments name
        if (cli is Cli.Film) {
            System.setProperty("java.awt.headless", "true")
            val f = cli.inputs.mapValues { Path.of(it.value) }
            val status = Film.run(Film.Args(Path.of(cli.sheet), Path.of(cli.out), f["song"], f["beats"], f["books"],
                f["lyrics"], f["logo"], f["cuts"]))
            kotlin.system.exitProcess(status)
        }
        // C3 X1W: the wheel's cells with the theme's icons likewise (it reads the theme under /usr/share/icons only)
        if (cli is Cli.WheelIcons) {
            System.setProperty("java.awt.headless", "true")
            return@runCli MotionCheck.wheelIcons(Path.of(cli.dir))
        }
        // --no-preview: the all-day service mode (DAILY.md) — no Swing window, no
        // X needed; the phone screen and the browser replica are the views. Set
        // BEFORE any AWT class loads so the JVM commits to headless.
        if (cli.headless) System.setProperty("java.awt.headless", "true")
        val cfg = Config.load()
        when (cli) {
            is Cli.SelfCheck -> SelfCheck.run(cfg)
            // 0.65 P7 item 9 (green-gate GG-8): DIR is read; the config's booksDir only when none is given
            is Cli.EpubCheck -> epubCheck(cli.dir?.let { Path.of(it) } ?: Path.of(cfg.booksDir))
            is Cli.MusicCheck -> MusicCheck.run(cfg)
            is Cli.GamesCheck -> GamesCheck.run(cfg, deep = cli.deep)
            is Cli.FeedCheck -> FeedCheck.run(cfg, live = cli.live, fixtures = Path.of(cli.fixtures))
            is Cli.CardRender -> CardSheet.run(cfg, Path.of(cli.dir))
            is Cli.Snapshot -> Snapshot.run(cfg, Path.of(cli.dir))
            is Cli.MotionCheck -> throw IllegalStateException("--motion-check runs before the config is read (above), never here")
            is Cli.LocalCheck -> throw IllegalStateException("--local-check runs before the config is read (above), never here")
            is Cli.PopoverCheck -> throw IllegalStateException("--popover-check runs before the config is read (above), never here")
            is Cli.WheelIcons -> throw IllegalStateException("--wheel-icons runs before the config is read (above), never here")
            is Cli.Film -> throw IllegalStateException("--film runs before the config is read (above), never here")
            is Cli.BleInfo -> bleInfo()
            is Cli.HostOnly -> runBlocking { hostOnly(cfg) }
            is Cli.Shell -> runShell(cfg, cli.mode, cli.remoteHost, preview = cli.preview)
        }
        0
    }

/** What an argument list asks of the program — [parseArgs]'s answer. */
internal sealed interface Cli {
    /** `--help` / `-h`: [USAGE] on stdout, exit 0, nothing else. */
    data object Usage : Cli

    /** A list that is not understood. [what] is the one line that names the argument; [USAGE]
     *  follows it on stderr and the exit status is [CLI_REFUSED]. Nothing else starts. */
    data class Refused(val what: String) : Cli

    /** An entry point that runs. [headless]: `--no-preview` was given, so `main` sets
     *  `java.awt.headless` before the config is read or an AWT class loads. */
    sealed interface Run : Cli { val headless: Boolean }

    /** The shell (`runShell`): [mode] is one of [DesktopStack.MODES]; [remoteHost] is the phone's
     *  host for `remote` and for the standby probe, null = the config's `phoneHost`. */
    data class Shell(val mode: String, val remoteHost: String?, val preview: Boolean) : Run {
        override val headless: Boolean get() = !preview
    }
    data class SelfCheck(override val headless: Boolean = false) : Run
    data class Snapshot(val dir: String, override val headless: Boolean = false) : Run
    /** [dir] null = no directory was given (the config's `booksDir`). */
    data class EpubCheck(val dir: String?, override val headless: Boolean = false) : Run
    data class MusicCheck(override val headless: Boolean = false) : Run
    data class GamesCheck(val deep: Boolean, override val headless: Boolean = false) : Run
    data class FeedCheck(val fixtures: String, val live: Boolean, override val headless: Boolean = false) : Run
    data class CardRender(val dir: String, override val headless: Boolean = false) : Run
    /** Build C1 (dec. A.15): the test programs on the simulator's engine, a strip each into [dir] (no default: it
     *  writes only where it is told). Always headless — it opens no window — and it reads no config. */
    data class MotionCheck(val dir: String) : Run {
        override val headless: Boolean get() = true
    }
    /** Build C2, stage DM2: Main's bound list on the simulator's hook at every height and both caches, a strip per
     *  case into [dir]. Always headless; it reads no config. */
    data class LocalCheck(val dir: String) : Run {
        override val headless: Boolean get() = true
    }
    /** POP P7: every popover box on the simulator at the four heights, both contracts, Cached text on and off, priced
     *  against `POPOVER.md` §3.9 into [dir]. Always headless; it reads no config. */
    data class PopoverCheck(val dir: String) : Run {
        override val headless: Boolean get() = true
    }
    /** C3 X1W (decisions BK (2)): the wheel's cells and block with the theme's icons beside the drawn set's, into [dir].
     *  Always headless; it reads no config. */
    data class WheelIcons(val dir: String) : Run {
        override val headless: Boolean get() = true
    }
    /** FILM F1, F2: the shell on the simulator from the cue sheet [sheet], its lens filmed into [out]; [inputs] are the
     *  run's other inputs by [FILM_INPUTS]' names (absent: none — a click on each cue, seconds only, an empty books
     *  directory, no logo). Always headless; it reads no config. */
    data class Film(val sheet: String, val out: String, val inputs: Map<String, String> = emptyMap()) : Run {
        override val headless: Boolean get() = true
    }
    data class BleInfo(override val headless: Boolean = false) : Run
    data class HostOnly(override val headless: Boolean = false) : Run

    /** Build S1-1 P6 (dec. A.6): a device command — a client call to the running service over loopback with the local
     *  secret, an exit status of its own; never a [Run] (nothing starts). */
    data class Client(val cmd: wm.damage.core.app.DeviceCli.Command) : Cli

    companion object {
        /** Where a tool writes or reads when no directory follows its flag — the values `main`
         *  held inline before [parseArgs]. */
        const val SNAPSHOT_DIR = "snapshots"
        const val CARD_DIR = "design/shots/cards"
        const val FEED_FIXTURES = "core/src/test/resources/feed"
    }
}

/** FILM F1, F2: the film's own inputs, `key=FILE` words after its SHEET and OUT. */
private val FILM_INPUTS = setOf("song", "beats", "books", "lyrics", "logo", "cuts")

/** The exit status of a refused argument list (the common "usage" status). */
internal const val CLI_REFUSED = 2

/** Every flag [parseArgs] knows. Anything else on the command line is the value of one of these or
 *  is refused. `CliTest` holds this list, [parseArgs] and [USAGE] to each other. */
internal val CLI_FLAGS: List<String> = listOf(
    "--transport", "--remote", "--sim", "--ble", "--no-preview",
    "--selfcheck", "--snapshot", "--epub-check", "--music-check", "--games-check", "--feed-check", "--card-render",
    "--motion-check", "--local-check", "--popover-check", "--wheel-icons", "--film", "--host-only", "--ble-info",
    "--devices", "--approve", "--deny", "--revoke",
    "--help", "-h")

/** What `--help` prints, and what follows the line that names a refused argument. */
internal val USAGE: String = """
    usage: desktop [--transport MODE [--remote HOST] | --remote HOST | --sim | --ble] [--no-preview]
           desktop ENTRY [--no-preview]
           desktop DEVICE-COMMAND
           desktop --help | -h

    Without an ENTRY the shell starts; without any argument, in auto with the preview window.
      --transport MODE    auto    the data host (the default): the phone drives; PC-direct BLE
                                  only by --transport ble or the replica probe drive=ble
                          sim     the firmware model in-process (development)
                          ble     PC-direct BLE
                          remote  drive through the phone's transport
      --sim, --ble        short for --transport sim, --transport ble
      --remote HOST       the phone at HOST; without --transport it means --transport remote
      --no-preview        headless, no window (the service runs --transport auto --no-preview)

    ENTRY, one at a time:
      --selfcheck                the scripted whole-stack check on the simulator
      --snapshot [DIR]           lens-truth PNGs of every surface (default: ${Cli.SNAPSHOT_DIR})
      --epub-check [DIR]         parse every book in DIR (default: the config's booksDir); exit 1 on a
                                 failure, on zero books or on a DIR that is not a directory
      --music-check              the real music library, read-only
      --games-check [deep]       the Hold'em ecology in memory; deep is the long run
      --feed-check [DIR] [live]  the feed engine over fixtures (default: ${Cli.FEED_FIXTURES});
                                 live fetches each source once
      --card-render [DIR]        the card sheets at 1x (default: ${Cli.CARD_DIR})
      --motion-check DIR         the motion test programs on the simulator, a strip PNG each into DIR;
                                 reads no config, opens no window; exit 1 when a program does not hold
      --local-check DIR          Main's bound list fired through the simulator's input hook at every
                                 cursor, both directions and the press, four heights, 160 and 256 KiB;
                                 a strip PNG per case into DIR; reads no config; exit 1 when one fails
      --popover-check DIR        every popover box (menu, notice, confirm, deck, chart, picture card, ask,
                                 a card from Claude) on the simulator at four heights, contract 2 and 1,
                                 Cached text on and off, priced against POPOVER.md §3.9; the table into
                                 DIR/popover-check.txt; reads no config; exit 1 when a bound fails
      --wheel-icons DIR          the switcher wheel's cells and block painted with the theme's icons
                                 beside the drawn set's, bytes into DIR/wheel-icons.txt; reads only
                                 /usr/share/icons, converts into DIR/icons; reads no config
      --film SHEET OUT [song=FILE] [beats=FILE] [books=DIR] [lyrics=FILE] [logo=FILE] [cuts=DIR]
                                 the shell on the simulator in real time from the cue sheet SHEET:
                                 the lens at 60 fps into OUT/film.mkv, OUT/final.mp4 with the song
                                 (without one, a click on each cue) and the labels, OUT/times.txt;
                                 beats is viz.py's DVIZ (then Music's visualizer data too) or one
                                 time in seconds a line; the song is Music's one track, lyrics its
                                 .lrc; logo a clip ahead of the film, whose length is the song time
                                 the film starts at; cuts the folder of `cut`'s clips (default: the
                                 sheet's); reads no config, opens no window; exit 1 when a take
                                 fails, and times.txt's first line says why
                                 The sheet, a cue a line, TIME seconds of the song or bN (beat N):
                                   TIME tap|double|up|down|hold|release [xN /STEP] · open NAME [/STEP]
                                   · set K=V … · set music.ROW=V · cut FILE LEN · label TEXT · end
                                 @TIME lands an input's picture on TIME, by the lag of the second of
                                   two warm-up takes: a tap's or a double's is its transition's first
                                   step; with no transition (a notch, a menu) it is the first change
                                   of any kind, so not under a visualizer, the clock's second or a
                                   play still running. An @ cue never fires before the cue above it:
                                   leave 0.15 s between them. One landed over a frame off is named
                                   on times.txt's first line and fails nothing
                                 open starts from Main at rest, up to 7 STEPs (0.25 s each, or /STEP)
                                   ahead of its TIME, with no acting cue in between; its notches keep
                                   their own times under an @ and may lie under a cut. After `set
                                   scrollEffect=…` leave 5 s before the next notch
                                 set music.viz=Bars, music.mm.viz=on: Music's Settings rows, the words
                                   they show, one with a space in quotes (music.viz="Mirror bars"); a
                                   wrong one is refused with the list
                                 Only notches on Main are judged (those in windows and menus are
                                   counted): each opens a play, and it plays to its end unless a later
                                   notch is inside it. One cut by the sheet's own tap or double is
                                   named and fails nothing (open at 0.25 s under a 19-step effect).
                                   One cut by anything else fails the take
                                 Shoot with the PC quiet: a step over one frame late fails the take
      --host-only                the content host alone, no shell
      --ble-info                 the BlueZ adapter and the devices it knows, no discovery

    DEVICE-COMMAND, one at a time: asks the running service on loopback with the local secret; nothing starts.
      --devices                  the approved devices, and the pages waiting with their codes
      --approve CODE LEVEL       approve the page waiting under CODE at view, control or full
      --deny CODE                refuse the page waiting under CODE
      --revoke ID                remove an approved device; its pages are told and closed
    Exit 0 done, 1 refused by the service, 3 the service or its local secret not reachable.

    An argument that is not listed here is refused with exit $CLI_REFUSED, and nothing starts.
    The shell and --host-only exit ${InstanceLock.EXIT_HELD} when another process holds the data directory
    (its ${InstanceLock.FILE}), and nothing starts.
""".trimIndent()

/**
 * Reads an argument list into what `main` will do. PURE: no I/O, no AWT, no `Config.load()` — `main`
 * calls it before anything else, and `CliTest` calls it with every list it can build.
 *
 * The rule: an accepted list means what it meant to the `"--flag" in args` chain this replaced
 * (`CliTest.anAcceptedLineMeansWhatItMeantBefore` holds that against a transcription of the chain),
 * and a list that chain would have run while dropping part of it is refused —
 *  - an argument that is no flag and no flag's value (the old chain started the shell);
 *  - two entry points, or a shell flag beside one (it ran the first in its own order);
 *  - two statements of the mode (`--transport` won over `--remote` over `--sim` over `--ble`);
 *  - `--transport` with no mode or `--remote` with no host (it went on as if the flag were absent);
 *  - a mode that is not one of [DesktopStack.MODES] (it bound the ports, then the stack threw
 *    [unknownStackMode]; the refusal is that sentence);
 *  - a flag given twice (it read the first).
 * One reading changes on purpose: a flag is never another flag's value. `--snapshot --no-preview`
 * wrote into a directory named `--no-preview`; it now writes headless into the default.
 * A value follows its flag directly; `deep` and `live` used to be read anywhere in the list.
 */
internal fun parseArgs(args: Array<String>): Cli {
    if (args.any { it == "--help" || it == "-h" }) return Cli.Usage
    // a flag is never taken as a value (value(), below), so this is exactly "the flag was given"
    val headless = "--no-preview" in args
    val modes = DesktopStack.MODES.joinToString(" | ")
    val seen = HashSet<String>()
    var entry: Pair<String, Cli.Run>? = null     // the entry point asked for, under the flag that named it
    var shellOnly: String? = null                // the first flag only the shell reads
    var transport: String? = null
    var remote: String? = null
    var client: Pair<String, Cli.Client>? = null // a device command, under its flag (build S1-1 P6)
    var i = 0
    // the argument after the flag at i when it is that flag's value: there, not blank, not a flag
    fun value(): String? = args.getOrNull(i + 1)?.takeIf { it.isNotBlank() && !it.startsWith("-") }?.also { i++ }
    fun word(w: String): Boolean = (args.getOrNull(i + 1) == w).also { if (it) i++ }
    while (i < args.size) {
        val a = args[i]
        if (a !in CLI_FLAGS) return Cli.Refused("unknown argument '$a'")
        if (!seen.add(a)) return Cli.Refused("$a is given twice")
        val run: Cli.Run? = when (a) {
            "--selfcheck" -> Cli.SelfCheck(headless)
            "--snapshot" -> Cli.Snapshot(value() ?: Cli.SNAPSHOT_DIR, headless)
            "--epub-check" -> Cli.EpubCheck(value(), headless)
            "--music-check" -> Cli.MusicCheck(headless)
            "--games-check" -> Cli.GamesCheck(deep = word("deep"), headless)
            "--feed-check" -> {
                // [DIR] [live]: `live` first is the word, never a directory of that name (as before)
                val liveFirst = word("live")
                val dir = if (liveFirst) null else value()
                Cli.FeedCheck(dir ?: Cli.FEED_FIXTURES, live = liveFirst || (dir != null && word("live")), headless)
            }
            "--card-render" -> Cli.CardRender(value() ?: Cli.CARD_DIR, headless)
            "--motion-check" -> Cli.MotionCheck(value() ?: return Cli.Refused("--motion-check needs a DIR to write its strips into"))
            "--local-check" -> Cli.LocalCheck(value() ?: return Cli.Refused("--local-check needs a DIR to write its strips into"))
            "--popover-check" -> Cli.PopoverCheck(value() ?: return Cli.Refused("--popover-check needs a DIR to write its table into"))
            "--wheel-icons" -> Cli.WheelIcons(value() ?: return Cli.Refused("--wheel-icons needs a DIR to write into"))
            "--film" -> {
                val sheet = value() ?: return Cli.Refused("--film needs a SHEET and an OUT directory")
                val out = value() ?: return Cli.Refused("--film needs an OUT directory after its SHEET")
                // its own inputs follow as key=value words (a flag is never a value)
                val opts = HashMap<String, String>()
                while (true) {
                    val w = args.getOrNull(i + 1)?.takeIf { !it.startsWith("-") && it.substringBefore('=', "") in FILM_INPUTS } ?: break
                    val k = w.substringBefore('=')
                    if (opts.put(k, w.substringAfter('=')) != null) return Cli.Refused("--film: $k= is given twice")
                    i++
                }
                Cli.Film(sheet, out, opts)
            }
            "--host-only" -> Cli.HostOnly(headless)
            "--ble-info" -> Cli.BleInfo(headless)
            "--transport" -> {
                val m = value() ?: return Cli.Refused("--transport needs a mode ($modes)")
                // the stack's own sentence, said here before anything starts: runShell said it
                // only from DesktopStack's constructor, after the ports were bound
                if (m !in DesktopStack.MODES) return Cli.Refused(unknownStackMode(m))
                transport = m
                null
            }
            "--remote" -> { remote = value() ?: return Cli.Refused("--remote needs a host"); null }
            "--sim", "--ble", "--no-preview" -> null
            "--devices", "--approve", "--deny", "--revoke" -> {
                val c = when (a) {
                    "--devices" -> wm.damage.core.app.DeviceCli.Command.List
                    "--approve" -> {
                        val code = value() ?: return Cli.Refused("--approve needs a CODE and a LEVEL (view | control | full)")
                        val level = value() ?: return Cli.Refused("--approve needs a LEVEL after the CODE (view | control | full)")
                        if (!wm.damage.core.app.Levels.valid(level)) return Cli.Refused("--approve: '$level' is not view, control or full")
                        wm.damage.core.app.DeviceCli.Command.Approve(code, level)
                    }
                    "--deny" -> wm.damage.core.app.DeviceCli.Command.Deny(value() ?: return Cli.Refused("--deny needs a CODE"))
                    else -> wm.damage.core.app.DeviceCli.Command.Revoke(value() ?: return Cli.Refused("--revoke needs a device ID"))
                }
                client?.let { return Cli.Refused("${it.first} and $a: one device command at a time") }
                client = a to Cli.Client(c)
                i++
                continue
            }
            // CLI_FLAGS names a flag this function has no branch for
            else -> return Cli.Refused("unknown argument '$a'")
        }
        if (run != null) {
            entry?.let { return Cli.Refused("${it.first} and $a: one entry point at a time") }
            entry = a to run
        } else if (a != "--no-preview" && shellOnly == null) shellOnly = a
        i++
    }
    client?.let { (flag, c) ->
        entry?.let { return Cli.Refused("${it.first} and $flag: one entry point at a time") }
        shellOnly?.let { return Cli.Refused("$it does not apply to $flag") }
        if (headless) return Cli.Refused("--no-preview does not apply to $flag")
        return c
    }
    entry?.let { (flag, run) ->
        shellOnly?.let { return Cli.Refused("$it does not apply to $flag") }
        return run
    }
    // the mode is said once: --transport MODE, or one short form. --remote HOST alone is a short
    // form (remote); beside --transport it only names the host, as it always did
    val said = listOfNotNull("--transport".takeIf { transport != null },
        "--remote".takeIf { remote != null && transport == null },
        "--sim".takeIf { it in seen }, "--ble".takeIf { it in seen })
    if (said.size > 1) return Cli.Refused("${said[0]} and ${said[1]}: the mode is said once " +
        "(--transport MODE beside --remote HOST keeps the host)")
    val mode = transport ?: when (said.firstOrNull()) {
        "--remote" -> "remote"
        "--sim" -> "sim"
        "--ble" -> "ble"
        else -> "auto"
    }
    return Cli.Shell(mode, remote, preview = !headless)
}

/** The one sentence for a transport mode nothing here can run. [DesktopStack] throws it for a mode
 *  its `when` does not build; [parseArgs] refuses `--transport MODE` with it for a MODE outside
 *  [DesktopStack.MODES], so the command line never reaches that throw. */
internal fun unknownStackMode(mode: String): String =
    "unknown stack mode '$mode' (sim | ble | remote; auto is the standby policy, not a stack)"

/**
 * Acts on an argument list: [USAGE] for `--help`, the refusal and [USAGE] for a list [parseArgs]
 * does not understand, [start] for everything else. Returns the process's exit status. [start] is
 * not called for the first two, so when they return nothing was read, bound or drawn.
 */
internal fun runCli(args: Array<String>, out: java.io.PrintStream, err: java.io.PrintStream,
                    client: ((Cli.Client) -> Int)? = null, start: (Cli.Run) -> Int): Int =
    when (val cli = parseArgs(args)) {
        Cli.Usage -> { out.println(USAGE); 0 }
        is Cli.Refused -> { err.println("desktop: ${cli.what}"); err.println(USAGE); CLI_REFUSED }
        // build S1-1 P6: a device command's own exit status; with no [client] (a test) nothing is called
        is Cli.Client -> client?.invoke(cli) ?: run { err.println("desktop: device commands are not run from here"); CLI_REFUSED }
        is Cli.Run -> start(cli)
    }

@Serializable
data class Config(
    val booksDir: String = System.getProperty("user.home") + "/books",
    val contentPort: Int = 7401,
    val transportPort: Int = 7402,
    val replicaPort: Int = 7403,
    val token: String = "",
    val dataDir: String = System.getProperty("user.home") + "/.damage",
    /** The phone's tailnet name or address for the seam (remote / auto modes). */
    val phoneHost: String = "aphone",
    /** The pair's addresses from the last successful PC-direct connect. */
    val leftAddress: String = "",
    val rightAddress: String = "",
    /** Tmux (TMUX.md verdict 1): ssh hosts the provider fans out to beyond
     *  this machine, e.g. {"name":"slappy","ssh":"slappy","sshPort":80}.
     *  Default EMPTY: a configured-but-down host shows in the staleness line
     *  every tick by design (no silent failures), so hosts are opted in when
     *  they are actually alive — slappy was 12 days offline when this shipped.
     *  A listed host without tmux simply contributes zero sessions. */
    val tmuxHosts: List<wm.damage.core.windows.tmux.TmuxHostCfg> = listOf(),
    /** Empty = the TmuxConfig defaults (the dozen keys · G2CC's slash
     *  snippets · the Claude-tuned wait patterns). Served to the phone with
     *  the session list, so this file is the ONE place to tune them. */
    val tmuxQuickKeys: List<String> = listOf(),
    val tmuxSnippets: List<String> = listOf(),
    val tmuxWaitPatterns: List<String> = listOf(),
    /** Torrents (TORRENTS.md, 2026-09-01): qBittorrent's Web API on this box
     *  — loopback with the localhost auth exemption, so the credentials stay
     *  empty; and the TorrentLeech account (the standing secrets rule: this
     *  file only, never the repo). */
    val qbtUrl: String = "http://127.0.0.1:8090",
    val qbtUser: String = "",
    val qbtPass: String = "",
    val torrentleechUser: String = "",
    val torrentleechPass: String = "",
    /** Music (MUSIC.md §9.7, 2026-09-02): the G2CC music system taken over
     *  whole — Postgres `g2cc` over the Unix socket (peer auth), Qdrant, the
     *  library roots, the legacy transcode cache read in place, our own cache,
     *  the enrichment package's Python (G2CC's venv until Damage owns one),
     *  yt-dlp, the Claude one-shot for the Ask lane, and the media endpoint's
     *  port. `musicAcoustidKey` is optional and lives ONLY in this file. */
    val musicDb: String = "g2cc",
    val musicSocketDir: String = "/run/postgresql",
    val musicQdrant: String = "http://127.0.0.1:6333",
    val musicQdrantCollection: String = "g2cc_music",
    val musicLibraryDirs: List<String> = listOf(System.getProperty("user.home") + "/Music"),
    val musicLegacyCache: String = System.getProperty("user.home") + "/.g2cc/media-cache",
    val musicCache: String = System.getProperty("user.home") + "/.damage/media-cache",
    val musicPython: String = "/home/user/G2CC/audio/venv/bin/python",
    val musicYtDlp: String = System.getProperty("user.home") + "/.local/bin/yt-dlp",
    val musicYoutubeDir: String = "YouTube",
    val musicClaudeModel: String = "opus",
    val musicClaudeEffort: String = "low",
    val musicQueueSize: Int = 25,
    val mediaPort: Int = 7404,
    val musicAcoustidKey: String = "",
    /** The enrichment package + viz.py (`audio/` in the repo, MUSIC.md §9.5). */
    val musicAudioDir: String = "/home/user/damagewm/audio",
    /** S1-4 (the lean spec's §3.6): the PC's player program, started at the first open that needs sound on the PC. */
    val musicPcPlayer: String = "/usr/bin/mpv",
    /** S1-4 (answer 1): the one output device the PC plays to, in the player's own form `pipewire/<node name>` as
     *  `mpv --audio-device=help` lists it (that listing opens no device); empty = PipeWire's default. Another form is
     *  refused in words at the player's start (`MpvProcess`), never played elsewhere. */
    val musicPcDevice: String = "",
    /** Feed (FEED.md §3.7, 2026-09-09): the sources (the day-one list when
     *  absent), the one user agent every fetch carries, and the engine's
     *  files (empty = `<dataDir>/feed`). Nothing here is a credential. */
    val feedSources: List<wm.damage.core.windows.feed.SourceCfg> = wm.damage.core.windows.feed.SourceCfg.DEFAULTS,
    val feedUserAgent: String = "damage-wm/0.1 (personal glasses client)",
    val feedDataDir: String = "",
    /** The setup page (`HANDOFF.md` §44, 2026-09-10): `/setup` + `/damage-apk`
     *  on the port and under the token G2CC's server used until it was
     *  retired, so the phone's bookmark and its link keep working. An empty
     *  `setupToken` means the replica token. */
    val setupPort: Int = 7300,
    val setupToken: String = "",
    /** Dev only (`HANDOFF.md` §73): the firmware model `--transport sim` runs against. 0 = the
     *  upstream build (contract 1, the 64 KiB cache, flat draws) — what a sim session has always
     *  been; 2 = a Damage contract-2 build (per-lens draws, 160 KiB, page staging), the build on
     *  the glasses, so a `glassdrive` walk of the simulator exercises the paths the phone runs.
     *  Nothing but the sim stack reads it; the service's standby and the BLE stack never do. */
    val simContract: Int = 0,
    /** Build W (R6; the lead's decisions A.1, A.5, A.6, B.4): the PC's reader of his home hub — it only READS.
     *  `haUrl` empty = the watcher is off, said at start. The hub's token is read from the file
     *  `haTokenFile` names (a file he already keeps; never a value in this file, never logged); the rules
     *  from `haRulesFile` (empty = `<dataDir>/bastion-rules.json`). Both are read once at start. */
    val haUrl: String = "",
    val haTokenFile: String = "",
    val haRulesFile: String = "",
    val haPollSec: Int = 10,
    val haSilentMin: Int = 5,
    /** The nightly copy of the state files (dec. A.2): `backupDir` empty = off, said at start; the folder is
     *  never created. `backupAt` is the local wall-clock time, HH:MM. */
    val backupDir: String = "",
    val backupKeep: Int = 14,
    val backupAt: String = "03:30",
    /** Dec. B.4: true turns the listeners' reach gate OFF (every listener answers on every interface) — the
     *  way back if the gate misjudges the network; said at start. */
    val reachOpen: Boolean = false,
    /** Build S1-1 P6 (dec. B.3; `CONTRACT.md` §10): the web interface listener's port; 0 = off, said at start. On
     *  by default, behind the reach gate, and with no approved device it serves only the page bundle and the pairing
     *  socket. `webHosts`: the names a page may be opened under beyond `localhost`, this machine's own name and the
     *  address a request arrives on (his tailnet name lives in this file, never in the tree). */
    val webPort: Int = wm.damage.core.web.WebServer.DEFAULT_PORT,
    val webHosts: List<String> = listOf(),
) {
    /** The PC-side feed engine (FEED.md §3.6): the configured sources on
     *  their pacer, articles extracted ahead, strips through AWT. */
    fun feedEngine(scope: CoroutineScope): wm.damage.core.windows.feed.FeedEngine =
        wm.damage.core.windows.feed.FeedEngine(
            feedSources,
            wm.damage.core.windows.feed.FeedStore(Path.of(feedDataDir.ifEmpty { "$dataDir/feed" })),
            wm.damage.core.windows.feed.PacedHttp(wm.damage.core.windows.feed.RealFeedHttp(feedUserAgent)),
            AwtImages(), scope, prefetchArticles = true, engineLabel = "PC")

    /** The PC-side music library (MUSIC.md §5): Postgres + Qdrant + the
     *  caches + the media endpoint's resolver. The leaf collaborators
     *  (resolver lanes, lyric sources, yt-dlp, the enrichment package) are
     *  wired by [wireMusicPlugins] as they exist. */
    fun musicLibrary(scope: CoroutineScope): wm.damage.core.windows.music.LocalMusicLibrary {
        val db = wm.damage.core.windows.music.MusicDb(PgDb(musicDb, musicSocketDir), musicLibraryDirs)
        val cacheRoot = Path.of(musicCache)
        val legacy = Path.of(musicLegacyCache).takeIf { Files.isDirectory(it) }
        val cache = wm.damage.core.windows.music.MediaCache(cacheRoot, legacy)
        val art = wm.damage.core.windows.music.Art(cacheRoot.resolve("art"))
        val qdrant = wm.damage.core.windows.music.Qdrant(musicQdrant, musicQdrantCollection)
        val scan = wm.damage.core.windows.music.LibraryScan(db, musicLibraryDirs)
        val tok = java.net.URLEncoder.encode(token, "UTF-8")
        val lib = wm.damage.core.windows.music.LocalMusicLibrary(db, cache, art, cacheRoot.resolve("viz"), qdrant, scan, scope,
            mediaUrl = { id, p -> "http://127.0.0.1:$mediaPort/track/$id?token=$tok&profile=${p.name}" },
            queueSize = musicQueueSize)
        lib.youtubeDir = Path.of(musicLibraryDirs.firstOrNull() ?: (System.getProperty("user.home") + "/Music")).resolve(musicYoutubeDir)
        MusicPlugins.wire(this, lib)
        return lib
    }

    /** The setup page + the APK route on [setupPort] (SetupServer), behind the PC's reach gate. */
    fun setupServer(reach: wm.damage.core.net.ReachGate): SetupServer =
        SetupServer(setupPort, setupToken.ifEmpty { token }, Path.of(dataDir).resolve("damage-wm.apk"), reach = reach)

    /** The media endpoint on [mediaPort], bound like the content port, behind the PC's reach gate. */
    fun mediaServer(lib: wm.damage.core.windows.music.LocalMusicLibrary, reach: wm.damage.core.net.ReachGate): wm.damage.core.windows.music.MediaServer =
        wm.damage.core.windows.music.MediaServer(mediaPort, token, reach) { id, p -> lib.resolveMedia(id, p) }

    /** The PC-side torrents provider: qBittorrent over loopback + the tracker
     *  session (null tracker = browse/search say so loudly). */
    fun torrentsProvider(scope: CoroutineScope): wm.damage.core.windows.torrents.LocalTorrentsProvider =
        wm.damage.core.windows.torrents.LocalTorrentsProvider(
            wm.damage.core.windows.torrents.QbtClient(qbtUrl, qbtUser, qbtPass),
            if (torrentleechUser.isNotEmpty()) wm.damage.core.windows.torrents.TorrentLeech(
                torrentleechUser, torrentleechPass, Path.of(dataDir).resolve("tl-cookies.json")) else null,
            Path.of(dataDir), scope, xdgOpen("torrents"))

    /** Build W: the alert store (`alerts.json` in the data directory; its epoch and sequence persist, dec. B.3). */
    fun alertStore(): wm.damage.core.bastion.AlertStore =
        wm.damage.core.bastion.AlertStore(Path.of(dataDir).resolve("alerts.json"))

    /** The watcher's rules file: `haRulesFile`, or `<dataDir>/bastion-rules.json` (the `feedDataDir` shape). */
    fun rulesPath(): Path = Path.of(haRulesFile.ifEmpty { "$dataDir/bastion-rules.json" })

    /** The feed engine's directory (the `feedEngine` resolution above). */
    fun feedDir(): Path = Path.of(feedDataDir.ifEmpty { "$dataDir/feed" })

    /** The reader of his home hub for this start ([wm.damage.core.bastion.BastionWatcher.build]): the token file
     *  and the rules read ONCE; says at start whether it runs and why not. An off watcher answers its reason as
     *  its state line and runs no loop. */
    fun bastionWatcher(store: wm.damage.core.bastion.AlertStore, scope: CoroutineScope,
                       presence: wm.damage.core.bastion.PhonePresence?): wm.damage.core.bastion.BastionWatcher =
        wm.damage.core.bastion.BastionWatcher.build(haUrl, haTokenFile, rulesPath(), haPollSec, haSilentMin, store, scope,
            presence = presence)

    /** Build W, package E (dec. F.3): the built-in value `damage.phone` — once a minute the local Tailscale daemon's
     *  status (`tailscale status --json`, a local read) for the peer at [phoneHost]. [say] takes the one line written
     *  at every change of the value (the log line is the class's own). Started by the caller. */
    fun phonePresence(scope: CoroutineScope, say: (String) -> Unit): wm.damage.core.bastion.PhonePresence =
        wm.damage.core.bastion.PhonePresence(phoneHost, wm.damage.core.bastion.PhonePresence::runTailscale,
            wm.damage.core.bastion.PhonePresence::interfaceNets, scope, say = say)

    /** The nightly copy, or null when it is off (said at start). A `backupAt` or `backupKeep` it cannot use is
     *  said and raises the copy's alert, so a copy that never runs is never silent. */
    fun nightlyCopy(store: wm.damage.core.bastion.AlertStore, scope: CoroutineScope): NightlyCopy? {
        val copyAlert = wm.damage.core.bastion.BastionWatcher.COPY
        if (backupDir.isEmpty()) {
            Log.i("backup", "nightly copy off: no backupDir in ${path()}")
            if (store.stateOf(copyAlert) != wm.damage.core.bastion.AlertState.CLEAR) store.clear(copyAlert)
            return null
        }
        val at = try { java.time.LocalTime.parse(backupAt) } catch (e: Exception) { null }
        val why = when {
            at == null -> "backupAt \"$backupAt\" is not a time of day as HH:MM"
            backupKeep < 1 -> "backupKeep $backupKeep is below 1"
            else -> null
        }
        if (why != null || at == null) {
            Log.e("backup", "nightly copy off: $why - fix ${path()} and restart")
            store.raise(copyAlert, wm.damage.core.bastion.Severity.NORMAL,
                "Nightly copy off: $why. Fix the config and restart Damage.", "", builtIn = true)
            return null
        }
        return NightlyCopy(Path.of(dataDir), Path.of(backupDir), backupKeep, at, rulesPath(), feedDir(), store, scope)
    }

    /** Dec. B.4: the PC's reach gate, ONE per process (every listener shares its refusal pacing). [sink] takes the
     *  paced refusal lines. `reachOpen` turns it off, said here once. */
    fun reachGate(sink: (String) -> Unit): wm.damage.core.net.ReachGate {
        if (reachOpen) Log.w("reach", "listener reach gate OFF (reachOpen) — every listener answers on every interface")
        return wm.damage.core.net.ReachGate(wm.damage.core.net.Side.PC, open = reachOpen, sink = sink)
    }

    fun tmuxHostList(): List<wm.damage.core.windows.tmux.TmuxHostCfg> =
        listOf(wm.damage.core.windows.tmux.TmuxHostCfg(localHostLabel())) + tmuxHosts

    fun tmuxConfig(): wm.damage.core.windows.tmux.TmuxConfig = wm.damage.core.windows.tmux.TmuxConfig(
        quickKeys = tmuxQuickKeys.ifEmpty { wm.damage.core.windows.tmux.TmuxConfig.DEFAULT_QUICK_KEYS },
        snippets = tmuxSnippets.ifEmpty { wm.damage.core.windows.tmux.TmuxConfig.DEFAULT_SNIPPETS },
        waitPatterns = tmuxWaitPatterns.ifEmpty { wm.damage.core.windows.tmux.TmuxConfig.DEFAULT_WAIT_PATTERNS },
    )
    companion object {
        private val json = Json { prettyPrint = true; ignoreUnknownKeys = true }

        fun path(): Path = Path.of(System.getProperty("user.home"), ".damage", "config.json")

        fun load(): Config {
            val p = path()
            if (Files.exists(p)) {
                val cfg = try {
                    json.decodeFromString(serializer(), Files.readString(p))
                } catch (e: Exception) {
                    // 🔴 NEVER written back. An earlier version fell back to
                    // `Config()` and then stored it because the fresh token
                    // differed — so one stray comma in a hand edit replaced
                    // the whole file, tracker credentials and tmux hosts
                    // included, with defaults on the next start (review §28
                    // #4). The defaults run for THIS start only, under a
                    // token nothing else knows, and the file is left for the
                    // person to fix; the Python side (audio/enrich/
                    // damage_config.py) refuses outright for the same reason.
                    Log.e("config", "unreadable $p — running on DEFAULTS for this start and " +
                        "leaving the file untouched: fix it and restart", e)
                    return Config(token = newToken()).also { warnBadMusicRoots(it) }
                }
                val fixed = if (cfg.token.isEmpty()) cfg.copy(token = newToken()) else cfg
                if (fixed != cfg) store(fixed)
                warnBadMusicRoots(fixed)
                return fixed
            }
            val fresh = Config(token = newToken())
            store(fresh)
            warnBadMusicRoots(fresh)
            return fresh
        }

        /** `musicLibraryDirs` is used verbatim by LibraryScan (which walks it)
         *  and MusicDb (which makes folder names relative to it). An empty
         *  list or a relative entry is not an error either of them can report:
         *  the scan simply finds nothing and every folder column shows an
         *  absolute path. Say so at load — the value is NOT substituted and the
         *  file is NOT rewritten, so what the user wrote is what runs (review 2
         *  2026-09-02; the enrichment package's damage_config.py warns the same
         *  way on the Python side). */
        private fun warnBadMusicRoots(cfg: Config) {
            if (cfg.musicLibraryDirs.isEmpty()) {
                Log.e("config", "musicLibraryDirs is EMPTY in ${path()} — the library scan will " +
                    "walk nothing and folder names will show as absolute paths; the catalog still " +
                    "comes from the ${cfg.musicDb} database")
                return
            }
            val relative = cfg.musicLibraryDirs.filterNot { it.startsWith("/") }
            if (relative.isNotEmpty()) {
                Log.e("config", "musicLibraryDirs entries are not absolute paths: $relative — " +
                    "the scan skips what it cannot resolve and folder names stay absolute")
            }
        }

        fun store(cfg: Config) {
            val p = path()
            Files.createDirectories(p.parent)
            Files.writeString(p, json.encodeToString(serializer(), cfg))
            Log.i("config", "wrote $p")
        }

        private fun newToken(): String {
            val b = ByteArray(24)
            SecureRandom().nextBytes(b)
            return b.joinToString("") { "%02x".format(it) }
        }

        /** This machine's short hostname as the local tmux host label —
         *  sessions read "claude · beardos" next to "build · slappy". */
        fun localHostLabel(): String = try {
            java.net.InetAddress.getLocalHost().hostName.substringBefore('.').ifEmpty { "local" }
        } catch (e: Exception) {
            "local"
        }
    }
}

/** Parse every book in the library and report — the extractor must survive the
 *  REAL shelf, not just fixtures. Exit 1 if any book fails. */
private fun epubCheck(dir: Path) { kotlin.system.exitProcess(epubCheckStatus(dir) { println(it) }) }

/** `--epub-check`'s work and its exit status, without the exit (a desktop test calls it). A DIR that is not a
 *  directory and a shelf of zero books are not a pass (0.65 P7 item 9, GG-8): `LocalContent` lists either as
 *  empty, and the step said 0 over a shelf it never read. */
internal fun epubCheckStatus(dir: Path, say: (String) -> Unit): Int {
    if (!Files.isDirectory(dir)) { say("$dir is not a directory — no books read"); return 1 }
    val lib = LocalContent(dir).library()
    say("${lib.size} books in $dir")
    if (lib.isEmpty()) { say("no books in $dir — nothing was checked"); return 1 }
    var bad = 0
    var imgTotal = 0
    var imgDecoded = 0
    val dec = AwtImages()
    // build S1-1, P5: each book's document (the web's) is checked against today's text, and what it drops is counted
    val docCounts = wm.damage.core.windows.reader.EpubDoc.Counts()
    var docBlocks = 0
    val docKinds = sortedMapOf<String, Int>()
    for (b in lib) {
        try {
            val t0 = System.currentTimeMillis()
            val book = wm.damage.core.windows.reader.Epub.load(Path.of(b.file))
            val doc = wm.damage.core.windows.reader.EpubDoc.load(Path.of(b.file))
            doc.checkText(book.text)?.let { why ->
                bad++
                say("  FAIL ${b.file}: the document is not today's text — $why")
            }
            docCounts.add(doc.counts)
            docBlocks += doc.blocks.size
            for (k in doc.blocks) docKinds.merge(k.kind.wire, 1, Int::plus)
            // decode every referenced image with the real decoder (2026-08-31):
            // an undecodable one shows as a placeholder, not a failure — but say so
            var ok = 0
            for ((_, bytes) in book.images) if (dec.decode(bytes) != null) ok++
            imgTotal += book.images.size
            imgDecoded += ok
            val imgNote = if (book.images.isEmpty()) ""
                else " · ${ok}/${book.images.size} images" +
                    (if (ok < book.images.size) " (rest undecodable — placeholders)" else "")
            say("  OK   ${b.title} — ${book.text.length / 1024}K chars, " +
                "${book.chapters.size} chapters, " +
                "${System.currentTimeMillis() - t0}ms" +
                (if (book.author.isNotEmpty()) " · ${book.author}" else "") + imgNote)
        } catch (e: Exception) {
            bad++
            say("  FAIL ${b.file}: ${e.message}")
        }
    }
    if (imgTotal > 0) say("images across the shelf: $imgDecoded/$imgTotal decode")
    say("documents across the shelf: $docBlocks blocks (${docKinds.entries.joinToString(", ") { "${it.value} ${it.key}" }}) · ${docCounts.line()}")
    return if (bad > 0) 1 else 0
}

/** Adapter enumeration only — a D-Bus read, no discovery, no connection: the
 *  one BlueZ check that is allowed before first light (HANDOFF.md §8.1 #2). */
/** The setup page next to the content host — loud, never fatal, on a bind
 *  failure (another instance, or G2CC's retired server started by hand). */
private fun startSetup(cfg: Config, scope: CoroutineScope, reach: wm.damage.core.net.ReachGate): SetupServer? = try {
    cfg.setupServer(reach).also { s -> bindOrRetry(scope, "setup page", cfg.setupPort) { s.start() } }
} catch (e: Exception) {
    Log.e("damage", "setup page failed to start on :${cfg.setupPort} (G2CC's server still up?)", e)
    null
}

/**
 * Build S1-1 P6 (dec. B.3): the web interface listener on `webPort` behind the process's reach gate, serving the
 * page bundle, the pairing socket, the `app` lane under the device secret and Reader's blobs; `webPort` 0 = off, said.
 * Both host builders call it; no tool flag does.
 *
 * Build S1-1 P7: the lane also serves the PC's own scopes the web client reads beside the record (`PcScopes`: Main's
 * cards, Reader's description and levels, one spine part, the diagnosis), sharing one `ReaderDocs` with the blobs, and
 * the listener serves the glasses' faces (`/font/`, resolved by fontconfig as the desktop's text does, once each).
 *
 * Build S1-2 Q2 (the spec's §2.4): the blob sources by id prefix — Reader's here, each converted window's from its
 * builder in [blobs] (the window registry's other running parts go to the lane through `AppNet.serve` before this) —
 * and the uploads a window's `upload` op mints ([uploads], made by [webUploads] at the process start), cancelled with
 * the connection that minted them.
 */
private fun startWeb(cfg: Config, scope: CoroutineScope, reach: wm.damage.core.net.ReachGate, web: wm.damage.core.web.WebAccess,
                     app: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                     readerCore: wm.damage.core.windows.reader.ReaderCore,
                     presence: wm.damage.core.bastion.PhonePresence,
                     uploads: wm.damage.core.web.Uploads,
                     blobs: Map<String, wm.damage.core.web.BlobSource> = emptyMap()): wm.damage.core.web.WebServer? {
    if (cfg.webPort == 0) {
        Log.i("web", "web interface off: webPort is 0 in ${Config.path()}")
        return null
    }
    // this machine's own name, read once (a failed read leaves the configured names and the arriving address)
    val own = try { java.net.InetAddress.getLocalHost().hostName } catch (e: Exception) {
        // The first deploy (2026-11-14): this PC's own name does not resolve, so the lookup throws and a page asked
        // for by that name was refused (403). The kernel's name needs no resolver.
        val kernel = try { Files.readString(Path.of("/proc/sys/kernel/hostname")).trim() } catch (e2: Exception) { "" }
        if (kernel.isNotEmpty()) {
            Log.i("web", "this machine's name read from the kernel (the resolver has none for it)")
            kernel
        } else {
            Log.w("web", "this machine's name could not be read (${e::class.simpleName}); webHosts and the arriving address still serve")
            null
        }
    }
    val docs = wm.damage.core.windows.reader.ReaderDocs(readerCore::pathOf)
    val sources = wm.damage.core.web.BlobSources(
        mapOf(wm.damage.core.web.ReaderBlobs.PREFIX to wm.damage.core.web.ReaderBlobs(readerCore, docs)) + blobs)
    val stamp = "desktop " + (DesktopStack::class.java.getResource("/damage-build.txt")?.readText()?.trim() ?: "unstamped")
    app.attach(wm.damage.core.app.PcScopes(appHost, readerCore, docs,
        names = { web.devices.rows().filter { !it.revoked }.associate { it.id to it.name } },
        diag = { kotlinx.serialization.json.buildJsonObject {
            put("build", kotlinx.serialization.json.JsonPrimitive(stamp))
            put("connections", kotlinx.serialization.json.JsonArray(app.connectionLines().map { kotlinx.serialization.json.JsonPrimitive(it) }))
        } }, cards = app::cards))
    app.addEndListener(uploads::connectionEnded)
    return try {
        web.server(cfg.webPort, reach, cfg.webHosts + listOfNotNull(own, own?.substringBefore('.')), app, sources, presence::tailnetName,
            webFonts(), uploads, vendor = wm.damage.core.web.ClassPathVendor(DesktopStack::class.java.classLoader))
            .also { s -> bindOrRetry(scope, "web interface", cfg.webPort) { s.start() } }
    } catch (e: Exception) {
        Log.e("damage", "web interface failed to start on :${cfg.webPort}", e)
        null
    }
}

/** Build S1-2 Q2 (the spec's §2.4, §5 V4): the uploads of this process over the data directory (`uploads.jsonl`), made
 *  at a PROCESS START by both host builders: a temp file a stopped process left is deleted, each said through [say]. */
private fun webUploads(cfg: Config, say: (String) -> Unit): wm.damage.core.web.Uploads =
    wm.damage.core.web.Uploads(Path.of(cfg.dataDir)).also { it.atStart(say) }

/**
 * POP P6a (D201 L1, L4): the agent's deck door and the decks' store and scopes, made at a PROCESS START by both host
 * builders after the notice record's raiser, before the content host can ask: `tools/damage-show` calls the door on the
 * `app` lane with the local secret; the store is `<dataDir>/decks`; [covers] is the glasses' faces on the PC.
 */
private fun deckParts(appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                      notices: wm.damage.core.app.NoticeCore, dataDir: Path,
                      covers: (String, wm.damage.core.text.FontSpec) -> Boolean, note: (String) -> Unit): wm.damage.core.app.Decks {
    val decks = wm.damage.core.app.Decks(appHost, notices, dataDir.resolve("decks"),
        { src, checked -> DeckParse.parse(src, if (checked) covers else null) },
        { file, text -> wm.damage.core.shell.Persistence.writeAtomic(file, text, sync = true) },
        { appNet.connected(wm.damage.core.app.Peer.PHONE.device) },
        picture = DeckPictures::rendition,
        writeBytes = { file, bytes -> wm.damage.core.shell.Persistence.writeAtomic(file, bytes, sync = true) }, note = note,
        // POP P6c (L8): Settings → Claude's `Notify · deck`, as the PC's record of Settings holds it (absent: on)
        notify = { wm.damage.core.shell.SettingsCore.notifyDeckIn(appHost.read(wm.damage.core.shell.SettingsCore.WINDOW).third.items) })
    appNet.register(decks)
    appNet.serveDecks(decks)
    Log.i("damage", "the deck door on the lane: decks raised as ${wm.damage.core.app.Notices.CLAUDE}, kept in ${decks.dir}")
    return decks
}

/**
 * Build S1-2 Q4 (the spec's §3.1, §2.3): Torrents' PC-served parts, made at a PROCESS START by both host builders over
 * the process-wide [provider], before the content host or the web listener can ask: the table and the tracker on the
 * `app` lane (each on its own describe executor), the program ops, Main's card, the pace per web viewer (`web:<conn>`;
 * the win channel keeps `remote`) and the notices — raised once, here, into the notice record from the provider's
 * events, its ring replayed (its first poll started in its `init`). Never per stack, never from a tool.
 */
private fun torrentsParts(appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                          provider: wm.damage.core.windows.torrents.LocalTorrentsProvider,
                          notices: wm.damage.core.app.NoticeCore): wm.damage.core.windows.torrents.TorrentsScopes {
    val scopes = wm.damage.core.windows.torrents.TorrentsScopes(appHost, provider)
    scopes.start()
    appNet.serve(wm.damage.core.windows.torrents.TorrentsCore.WINDOW, scopes.table, scopes.program, scopes::card)
    appNet.serve(wm.damage.core.windows.torrents.TorrentsCore.WINDOW, scopes.tracker)
    scopes.watch(appNet.viewers) { who, focused, pace -> provider.setFocusedBy(who, focused, pace) }
    scopes.core.attachNotices(provider, provider.epoch, notices)
    Log.i("damage", "Torrents' core on the PC record (${scopes.core.window}): its table, tracker and program ops on the lane, its notices raised here")
    return scopes
}

/**
 * Build S1-3 B16 (the spec's B2): Feed's PC-served parts, made at a PROCESS START by both host builders over the
 * process-wide [engine], after its migration: the description and pages, the reading scopes (their own executor), the
 * program ops, Main's card; its notices raised once, here, from the engine's changes, and the record's Fetch and Keep
 * handed to the engine. Never per stack, never from a tool.
 */
private fun feedParts(appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                      engine: wm.damage.core.windows.feed.FeedEngine,
                      notices: wm.damage.core.app.NoticeCore): wm.damage.core.windows.feed.FeedScopes {
    val scopes = wm.damage.core.windows.feed.FeedScopes(appHost, engine)
    scopes.start()
    appNet.serve(wm.damage.core.windows.feed.FeedCore.WINDOW, scopes.table, scopes.program, scopes::card)
    appNet.serve(wm.damage.core.windows.feed.FeedCore.WINDOW, scopes.reading)
    scopes.core.startOnPc(appHost, notices, engine::configure)
    Log.i("damage", "Feed's core on the PC record (${scopes.core.window}): its scopes and program ops on the lane, its notices raised here")
    return scopes
}

/**
 * Build S1-3 B16: Tmux's PC-served parts, made at a PROCESS START by both host builders over the process-wide
 * [provider], before the content host or the web listener can ask: its scopes, its program ops on one thread (keys in
 * arrival order), its live sources (the frames; the control-mode stream, which ends with its last viewer and with this
 * process), Main's card, and the alerts — raised once, here, into the notice record. Never per stack, never from a tool.
 */
private fun tmuxParts(appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                      provider: wm.damage.core.windows.tmux.LocalTmuxProvider,
                      notices: wm.damage.core.app.NoticeCore): wm.damage.core.windows.tmux.TmuxScopes {
    val scopes = wm.damage.core.windows.tmux.TmuxScopes(appHost, provider,
        wm.damage.core.windows.tmux.TmuxStream(provider::controlArgv))
    scopes.start()
    appNet.serve(wm.damage.core.windows.tmux.TmuxCore.WINDOW, scopes.table, scopes.program, scopes::card,
        pool = scopes.pool, live = scopes.live)
    scopes.core.attachAlerts(provider, notices) {
        wm.damage.core.app.WindowState(wm.damage.core.windows.tmux.TmuxCore.WINDOW,
            appHost.read(wm.damage.core.windows.tmux.TmuxCore.WINDOW).third.items)
    }
    Log.i("damage", "Tmux's core on the PC record (${scopes.core.window}): its scopes, keys and live sources on the lane, its alerts raised here")
    return scopes
}

/**
 * Build S1-5 G: Games' PC-served part, made at a PROCESS START by both host builders after its migration: Main's card,
 * read from the PC record (Games has no page and no program ops; its one engine host is the glasses' presenter).
 */
private fun gamesParts(appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost): wm.damage.core.windows.games.GamesCore {
    val core = wm.damage.core.windows.games.GamesCore()
    val w = wm.damage.core.windows.games.GamesCore.WINDOW
    appNet.serve(w, card = { core.card(wm.damage.core.app.WindowState(w, appHost.read(w).third.items)) })
    Log.i("damage", "Games' core on the PC record ($w): its card on the lane")
    return core
}

/** Build S1-1 P7: the glasses' faces for the web's glass theme, each resolved by fontconfig once (as `AwtText` resolves
 *  them); a face that is not installed is said once and answered 404. */
private fun webFonts(): wm.damage.core.web.FontSource {
    val found = java.util.concurrent.ConcurrentHashMap<String, java.util.Optional<Path>>()
    return wm.damage.core.web.FontSource { name ->
        found.computeIfAbsent(name) {
            val face = wm.damage.core.text.Face.entries.firstOrNull { f -> name.startsWith(f.name.lowercase() + "-") }
            val file = face?.let { f -> try { fcMatchFile(f.family, name.endsWith("-bold")) } catch (e: Exception) {
                Log.w("web", "fc-match for ${f.family} failed (${e::class.simpleName}: ${e.message})"); null
            } }
            if (file == null) Log.w("web", "the face $name is not installed on this PC; the glass theme falls back to the page's own")
            java.util.Optional.ofNullable(file?.let { Path.of(it) })
        }.orElse(null)
    }
}

/** §72 (2026-11-08): start a server, or, when its port is taken (another instance still holding
 *  it, as the 10-20 JVM stuck in its own SIGTERM handler did on 2026-11-07), say so once and
 *  retry on pacing until it binds. The alternative was to run "started" while serving nothing.
 *  Pacing, not a timeout: the wait ends when the port is free, and the init script's KILL step
 *  frees it. A failure that is not a busy port propagates to the caller's handler, as before.
 *  Returns true when bound now; [onBound] runs when a later retry binds. */
internal fun bindOrRetry(scope: CoroutineScope, what: String, port: Int, onBound: () -> Unit = {},
                         retryMs: Long = BIND_RETRY_MS, start: () -> Unit): Boolean {
    try {
        start()
        return true
    } catch (e: java.net.BindException) {
        Log.e("damage", "$what could not bind :$port (${e.message}) — another instance? retrying every ${retryMs / 1000.0} s until the port is free")
    }
    scope.launch(Dispatchers.IO) {
        while (isActive) {
            delay(retryMs)             // pacing between attempts
            try {
                start()
                Log.i("damage", "$what bound :$port")
                onBound()
                return@launch
            } catch (e: java.net.BindException) {
                // still taken: said once above
            } catch (e: Exception) {
                Log.e("damage", "$what: retrying the bind failed for another reason — no further retries", e)
                return@launch
            }
        }
    }
    return false
}

/** The music library + its media endpoint, or null (loudly) when Postgres
 *  is not reachable at start — the rest of the host keeps serving. The
 *  catalog builds on the first request (or the first driver's cursor). */
private fun startMusic(cfg: Config, scope: CoroutineScope, reach: wm.damage.core.net.ReachGate): wm.damage.core.windows.music.LocalMusicLibrary? = try {
    val lib = cfg.musicLibrary(scope)
    lib.db.migrate()
    cfg.mediaServer(lib, reach).also { m -> bindOrRetry(scope, "media endpoint", cfg.mediaPort) { m.start() } }
    scope.launch(Dispatchers.IO) {
        // the rule-managed playlists first (MUSIC.md §9.8 — G2CC's boot refresh,
        // ours since 2026-09-10), then the catalog picks up what moved
        try { lib.adaptive.refreshAll("host start") }
        catch (e: Exception) { Log.e("damage", "adaptive playlists refresh at start failed (the library is served as it is)", e) }
        try { lib.refreshCatalog(force = true) } catch (e: Exception) { /* the state line says */ }
    }
    lib
} catch (e: Exception) {
    Log.e("damage", "music library unavailable — Postgres/Qdrant/the cache did not come up; the music channel is not served", e)
    null
}

/** S1-4 K: Music on the PC record — the window channel's service with the relay, the PC's player on the record as host
 *  `pc`, and the door for the phone's verbs; the source every stack's glasses presenter reads (device `local`). */
private class MusicParts(val service: wm.damage.core.windows.music.MusicService,
                         val player: wm.damage.desktop.music.PcMusicPlayer,
                         val core: wm.damage.core.windows.music.MusicCore,
                         val source: wm.damage.core.app.WindowSource)

/** S1-4 K: made once per process in both PC host builders, after Music's migration. Nothing here starts the player
 *  program (it starts at the first open that needs sound, and ends with this JVM through its stdin). */
private fun musicParts(cfg: Config, appNet: wm.damage.core.app.AppNet, appHost: wm.damage.core.app.AppHost,
                       lib: wm.damage.core.windows.music.LocalMusicLibrary, notices: wm.damage.core.app.NoticeCore,
                       journal: (String) -> Unit): MusicParts {
    val dir = Files.createDirectories(Path.of(cfg.dataDir).resolve("music"))
    val device = cfg.musicPcDevice.ifEmpty { null }
    val process = wm.damage.desktop.music.MpvProcess(listOf(cfg.musicPcPlayer), dir, device)
    val service = wm.damage.core.windows.music.MusicService(lib)
    service.phoneUp = { appNet.connected(wm.damage.core.app.Peer.PHONE.device) }
    appNet.addEndListener { service.phoneEnded() }
    val player = wm.damage.desktop.music.PcMusicPlayer(lib, process, device,
        media = { t -> lib.resolveMedia(t.id, wm.damage.desktop.music.PcMusicPlayer.LOSSLESS).first.toString() },
        notice = { text -> notices.raise("music", "output", text, wm.damage.core.windows.music.MusicCore.WINDOW, null, "Music") })
    player.journal = { line -> journal("music $line") }
    val core = wm.damage.core.windows.music.MusicCore()
    val source = wm.damage.core.app.LocalWindowSource(core,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    player.bind(source, wm.damage.core.windows.music.MusicCore.PC) { verb, args, done -> service.relay(verb, args, done) }
    service.program = wm.damage.core.windows.music.MusicProgram(player, service::relay,
        { appNet.connected(wm.damage.core.app.Peer.PHONE.device) }, note = { line -> journal("program $line") })
    Log.i("damage", "Music's core on the PC record (${core.window}): the PC's player as host pc, the relay on the music channel")
    return MusicParts(service, player, core, source)
}

/** S1-4 K: at the process's orderly end, the PC's player writes its exact place and its program is stopped; the record's
 *  line is on disk before this returns. */
private fun endMusic(parts: MusicParts?, appHost: wm.damage.core.app.AppHost) {
    if (parts == null) return
    try {
        parts.player.close("the PC service stopped")
        appHost.executor.call { }
    } catch (e: Exception) {
        Log.e("damage", "Music's orderly end failed", e)
    }
}

private fun bleInfo() {
    try {
        val link = BlueZDbus()
        val a = link.adapter()
        println("BlueZ adapter ${a.name} ${a.address} powered=${a.powered} (${a.path})")
        val known = link.peers()
        println("${known.size} device(s) already known to BlueZ (no discovery was run):")
        for (p in known) println("  ${p.address}  '${p.name}'  connected=${p.connected}")
        link.close()
        kotlin.system.exitProcess(0)
    } catch (e: Exception) {
        println("BlueZ not usable: ${e.message}")
        e.printStackTrace()
        kotlin.system.exitProcess(1)
    }
}

/**
 * "Open on PC" (`FilesProvider.openOnPc`, `TorrentsProvider.openOnPc`): `xdg-open` on the PC's display — `DISPLAY` is
 * `:0.0` when the service's environment has none — fired and detached; a refusal shows up fast, so the program's output
 * is read and a non-zero exit is logged under [tag]. The one copy (stage OP, `C3-decisions` Part DG): this host hands it
 * to the two providers it builds, and it is private to this file, so no check or test can reach it.
 */
private fun xdgOpen(tag: String): (String) -> Unit = { target ->
    val env = HashMap(System.getenv())
    if (env["DISPLAY"].isNullOrEmpty()) env["DISPLAY"] = ":0.0"
    val pb = ProcessBuilder("xdg-open", target)
    pb.environment().putAll(env)
    pb.redirectErrorStream(true)
    val p = pb.start()
    Thread({
        try {
            val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
            val code = p.waitFor()
            if (code != 0) Log.w(tag, "xdg-open '$target' exited $code: ${out.take(200)}")
        } catch (e: Exception) {
            Log.w(tag, "xdg-open '$target': ${e.message}")
        }
    }, "$tag-xdg-open").apply { isDaemon = true }.start()
}

private suspend fun hostOnly(cfg: Config) {
    // R2 (RE-3): first, the data directory — the same store, ports and engines as the service's; a
    // directory another process holds ends this start here (exit 4, one stderr line)
    InstanceLock.claimOrExit(Path.of(cfg.dataDir))
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // build W (dec. B.4): one reach gate for every listener; host-only has no journal writer, so its
    // refusal lines go to the log alone
    val reach = cfg.reachGate { line -> Log.w("reach", line) }
    val tmux = wm.damage.core.windows.tmux.LocalTmuxProvider(cfg.tmuxHostList(), cfg.tmuxConfig(), scope)
    // the PC store: the migrations still to run read it (no shell in host-only)
    val store = Persistence(Path.of(cfg.dataDir).resolve("state.json"))
    store.load()
    val filesLocal = wm.damage.core.windows.files.LocalFilesProvider(
        Path.of(cfg.booksDir), Path.of(cfg.dataDir).resolve("trash"), xdgOpen("files"), AwtImages(),
        decksDir = Path.of(cfg.dataDir).resolve("decks"))     // POP P6c: Files' `Claude` location
    val themeIcons = ThemeIcons(AwtImages(), Path.of(cfg.dataDir).resolve("icons"))
    val torrents = cfg.torrentsProvider(scope)
    val music = startMusic(cfg, scope, reach)
    val feed = cfg.feedEngine(scope)
    // build W: the alert store, the reader of his hub and the nightly copy — as in the service's runShell
    val alerts = cfg.alertStore()
    // package E (dec. F.3): damage.phone; host-only has no journal writer, so its changes go to the log alone
    val presence = cfg.phonePresence(scope) { }
    val watcher = cfg.bastionWatcher(alerts, scope, presence)
    // package F (W-decisions G.3): the phone's reports reach damage.phone and its path signal goes back to the phone
    val bastion = wm.damage.core.bastion.BastionService(alerts, watcher::stateLine, scope, presence)
    // build S1-1 (P2, dec. D.3): the PC's record, opened at this process start as in runShell, and the `app` lane on
    // the content port; host-only has no journal writer, so the record's notes go to the log alone
    val appHost = wm.damage.core.app.AppHost.atProcessStart(Path.of(cfg.dataDir), scope,
        wm.damage.core.app.RecordAlerts.of(alerts), null)
    // build S1-1 (P6): the local secret (written when missing) and the device table, at this process start as in
    // runShell; the `app` lane, shared by the content host and the web listener, serves the device table at full
    val web = wm.damage.core.web.WebAccess.atProcessStart(Path.of(cfg.dataDir)) { line -> Log.i("web", line) }
    val appNet = wm.damage.core.app.AppNet(appHost, devices = web.core)
    // build S1-2 (Q3): the notice record's raiser, at this process start as in runShell (Quiet hours read from the
    // record's Global row at each raise, S1-5 S); host-only runs no shell, so it has no notice mirror (absent on purpose)
    // build S1-5 (S): Settings' values from before the conversion, before the raiser below reads its Quiet hours from them
    wm.damage.core.shell.SettingsMigration.onHost(appHost, store) { }
    val noticeCore = wm.damage.core.app.NoticeCore.atProcessStart(appHost,
        { wm.damage.core.shell.SettingsCore.onHost(appHost).quietHours }, null)
    deckParts(appNet, appHost, noticeCore, Path.of(cfg.dataDir), AwtText()::covers) { }    // POP P6a, as in runShell
    // build S1-2 (Q4): Torrents' parts on the lane and its notices, as in runShell (host-only has no presenter: the
    // core serves the web and raises the notices)
    torrentsParts(appNet, appHost, torrents, noticeCore)
    // build S1-3 (B7, B16): Feed's parts on the lane and its notices
    val feedScopes = feedParts(appNet, appHost, feed, noticeCore)
    // build S1-3 (B15, B16): Tmux's parts on the lane and its alerts, as in runShell (host-only has no presenter)
    tmuxParts(appNet, appHost, tmux, noticeCore)
    // build S1-4 (K): Music's state from before its conversion, then its parts (the PC's player, the relay, the door);
    // the player writes its place at the process's end
    val musicParts = music?.let { lib ->
        wm.damage.core.windows.music.MusicMigration.onHost(appHost, store) { }
        musicParts(cfg, appNet, appHost, lib, noticeCore) { line -> Log.i("music", line) }
    }
    // build S1-5 (G): Games' state from before its conversion, then its card on Main (host-only has no presenter)
    wm.damage.core.windows.games.GamesMigration.onHost(appHost, store) { }
    gamesParts(appNet, appHost)
    Runtime.getRuntime().addShutdownHook(Thread({ endMusic(musicParts, appHost) }, "damage-music-end"))

    // build S1-2 (Q5): Files on the PC record: the one job slot every PC caller meets (the phone's glasses through the
    // window channel, the web's program ops), its scopes, ops, blobs and card on the lane; host-only has no presenter
    val hostUploads = webUploads(cfg) { line -> Log.i("uploads", line) }
    val filesPc = wm.damage.core.windows.files.FilesPc(appHost, filesLocal, cfg.booksDir, hostUploads, FilesThumbs::jpeg)
    filesPc.serveOn(appNet)
    val filesProvider = filesPc.slotted

    // build S1-1 (P5): with the PC's reader index (`reader-index.json`, a cache: not in the nightly copy), walked one
    // book at a time after each shelf scan; the first scan is here, so the index is current before a web page asks
    val readerCore = wm.damage.core.windows.reader.ReaderCore(LocalContent(Path.of(cfg.booksDir)), scope,
        wm.damage.core.windows.reader.ReaderIndex(Path.of(cfg.dataDir).resolve("reader-index.json"), scope))
    readerCore.refreshLibrary()
    Log.i("damage", "Reader's core on the PC record (${readerCore.window}); no presenter in host-only")
    val health = startHealth(appNet, appHost, noticeCore, watcher, alerts, readerCore, Path.of(cfg.dataDir), scope)   // R-b H1
    val host = ContentHostServer(LocalContent(Path.of(cfg.booksDir)), cfg.contentPort, cfg.token,
        tmux = tmux,
        win = mapOf("files" to wm.damage.core.windows.files.FilesService(filesProvider),
            "torrents" to wm.damage.core.windows.torrents.TorrentsService(torrents),
            "feed" to wm.damage.core.windows.feed.FeedService(feed),
            "bastion" to bastion) +
            (musicParts?.let { mapOf("music" to it.service) } ?: emptyMap()),
        icons = themeIcons, reach = reach, app = appNet, localSecret = web::localSecret)
    bindOrRetry(scope, "content host", cfg.contentPort) { host.start() }   // §72, as in the standby host
    startSetup(cfg, scope, reach)
    // build S1-2 (Q2): the uploads, at this process start as in runShell; host-only's lines go to the log alone (Q5: made
    // above, with Files, whose upload op mints them; Files' blobs beside Reader's)
    startWeb(cfg, scope, reach, web, appNet, appHost, readerCore, presence, hostUploads,
        blobs = mapOf(wm.damage.core.windows.files.FilesBlobs.PREFIX to filesPc.blobs,
            wm.damage.core.windows.feed.FeedBlobs.PREFIX to feedScopes.blobs))
    watcher.start()
    presence.start()
    cfg.nightlyCopy(alerts, scope).also(health::copy)?.start()
    Log.i("damage", "content host only — serving ${cfg.booksDir} + tmux + files + torrents + music + feed + bastion + icons + app on :${cfg.contentPort}; Ctrl-C to stop")
    kotlinx.coroutines.awaitCancellation()
}

/**
 * One shell + transport + keeper for a mode. Rebuilt whole when the mode
 * changes (the Settings "Target" row), like the phone's stack: the shell is
 * bound to one transport for its lifetime, and persisted state carries over.
 */
class DesktopStack(
    private val cfg: Config,
    val mode: String,
    private val remoteHost: String?,
    private val text: wm.damage.core.text.TextRasterizer,
    private val onStatus: (String) -> Unit,
    private val onSwitch: (String) -> Unit,
    /** The process-wide tmux provider (outlives stack rebuilds; also serves
     *  the phone through the content host). Null only in tools that need no
     *  tmux window. */
    private val tmux: wm.damage.core.windows.tmux.TmuxProvider? = null,
    /** The ONE process-wide view store, shared by every stack. Null builds a
     *  private store (tools). */
    private val sharedStore: Persistence? = null,
    /** The process-wide filesystem provider (Files window; also served to the
     *  phone through the content host). Null in tools. */
    private val files: wm.damage.core.windows.files.FilesProvider? = null,
    /** Theme icons (2026-09-01) — process-wide, also serves the phone. */
    private val themeIcons: ThemeIcons? = null,
    /** The process-wide torrents provider (TORRENTS.md) — qBittorrent + the
     *  tracker; also served to the phone through the content host. */
    private val torrents: wm.damage.core.windows.torrents.TorrentsProvider? = null,
    /** The process-wide music library (MUSIC.md); null in tools. */
    private val music: wm.damage.core.windows.music.MusicLibrary? = null,
    /** The process-wide feed engine (FEED.md §3.6) — the local window reads
     *  it directly; the phone reads it over the window channel. Null in tools. */
    private val feed: wm.damage.core.windows.feed.FeedProvider? = null,
    /** Build S1-1 P4: Reader's process-wide core and the source on the PC record its presenter reads (device
     *  `local`); null in tools, which build Reader the way it was built before (`ReaderWindow`, a record in memory). */
    private val reader: Pair<wm.damage.core.windows.reader.ReaderCore, wm.damage.core.app.WindowSource>? = null,
    /** Build S1-2 Q3: the process's notice mirror (it outlives the stack; this stack's shell is its sink while it
     *  runs); null in tools, whose shells show only their own notices, as before. */
    private val notices: wm.damage.core.app.NoticeMirror? = null,
    /** POP P6b: the process's deck fetch (its store's cards); null in tools. */
    private val deckFetch: wm.damage.core.app.DeckFetch? = null,
    /** Build S1-2 Q4: Torrents' process-wide core and the source on the PC record its presenter reads (device `local`);
     *  null in tools, which build Torrents the way it was built before (`TorrentsWindow`, a record in memory). */
    private val torrentsCore: Pair<wm.damage.core.windows.torrents.TorrentsCore, wm.damage.core.app.WindowSource>? = null,
    /** Build S1-3 B16: Feed's process-wide core and the source on the PC record its presenter reads (device `local`);
     *  null in tools, which build Feed the way it was built before (`FeedWindow`, a record in memory). */
    private val feedCore: Pair<wm.damage.core.windows.feed.FeedCore, wm.damage.core.app.WindowSource>? = null,
    /** Build S1-3 B16: Tmux's process-wide core and the source on the PC record its presenter reads (device `local`);
     *  null in tools, which build Tmux the way it was built before (`TmuxWindow`, a record in memory). */
    private val tmuxCore: Pair<wm.damage.core.windows.tmux.TmuxCore, wm.damage.core.app.WindowSource>? = null,
    /** Build S1-4 K: the PC's player, Music's core and the source on the PC record its presenter reads (device `local`);
     *  null in tools, which build no Music window. */
    private val musicPc: Triple<wm.damage.core.windows.music.MusicPlayer, wm.damage.core.windows.music.MusicCore,
        wm.damage.core.app.WindowSource>? = null,
    /** Build S1-5 G: Games' core and the source on the PC record its presenter reads (device `local`); null in tools,
     *  which build Games the way it was built before (`GamesWindow`, a record in memory). */
    private val gamesCore: Pair<wm.damage.core.windows.games.GamesCore, wm.damage.core.app.WindowSource>? = null,
    /** Build S1-5 S: Settings' source on the PC record (device `local`; it outlives the stack, whose shell leaves it at
     *  the stop); null in tools, whose shells keep their settings in their own store, as before. */
    private val settingsSource: wm.damage.core.app.WindowSource? = null,
) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private fun ble(): Transport = BlueZTransport(BlueZDbus(), scope,
        cachedAddresses = { Config.load().let { it.leftAddress.ifEmpty { null } to it.rightAddress.ifEmpty { null } } },
        rememberAddresses = { l, r -> Config.store(Config.load().copy(leftAddress = l, rightAddress = r)) },
        c1StageFile = Path.of(cfg.dataDir).resolve(wm.damage.core.transport.CfwTransportBase.C1_STAGE_FILE))

    private fun remote(): Transport =
        RemoteTransportClient(remoteHost ?: cfg.phoneHost, cfg.transportPort, cfg.token, scope)

    val transport: Transport = when (mode) {
        "sim" -> SimTransport(GlassFirmwareSim().also { if (cfg.simContract >= 2) it.damageContract = cfg.simContract }, scope)
        "ble" -> ble()
        "remote" -> remote()
        // "auto" builds NO stack: it is the standby policy in runShell (§19.2)
        // — a stack only exists while the APK is not available
        else -> throw IllegalArgumentException(unknownStackMode(mode))
    }
    val shell: Shell
    val keeper: ShellKeeper
    /** The core and source outlive the stack: its presenter leaves their listeners at the stop. */
    private val readerGlasses: wm.damage.core.windows.reader.ReaderGlasses

    /** S1-2 Q5: this stack's Files presenter and its source on the PC record (closed at the stop; null in tools).
     *  Declared before `init`, which sets them. */
    private var filesGlasses: wm.damage.core.windows.files.FilesGlasses? = null
    private var filesSource: wm.damage.core.app.LocalWindowSource? = null
    /** S1-5 G: this stack's Games presenter (it leaves its source at the stop). Declared before `init`, which sets it. */
    private var gamesWindow: wm.damage.core.windows.games.GamesGlasses? = null
    /** This stack's Tmux, Torrents, Music and Feed presenters (each leaves its provider and source at the stop), declared
     *  before `init`, which sets them, as the Files and Games fields are. S1-5 S: where they stood, after the `init`, they
     *  read as reset to null at the constructor's end; the compiler emits no store for a `= null` initializer (read in the
     *  constructor's bytecode), and the stop did detach them. */
    private var tmuxWindow: wm.damage.core.windows.tmux.TmuxWindow? = null
    private var torrentsWindow: wm.damage.core.windows.torrents.TorrentsWindow? = null
    private var musicWindow: wm.damage.core.windows.music.MusicGlasses? = null
    private var feedWindow: wm.damage.core.windows.feed.FeedWindow? = null

    init {
        val dataDir = Path.of(cfg.dataDir)
        val persistence = sharedStore ?: Persistence(dataDir.resolve("state.json"))
        shell = Shell(text, transport, persistence, dataDir.resolve("journal.jsonl"), scope)
        shell.loopClock = JvmLoopClock          // build W, package G (E4): the `slow` note's clocks (host-only runs no shell)
        shell.buildTag = "desktop " + (DesktopStack::class.java.getResource("/damage-build.txt")?.readText()?.trim() ?: "unstamped")
        shell.iconSource = themeIcons
        shell.settingsSource = settingsSource
        notices?.let { m ->
            shell.noticeInput = m
            m.attach(shell.noticeSink)
        }
        deckFetch?.let { f -> shell.deckFetch = f; f.attach(shell.deckSink) }     // POP P6b
        readerGlasses = reader?.let { (core, source) ->
            wm.damage.core.windows.reader.ReaderGlasses(text, core, source, scope, AwtImages())
        } ?: ReaderWindow(text, LocalContent(Path.of(cfg.booksDir)), scope, AwtImages())
        shell.register(readerGlasses)
        tmux?.let { p ->
            // build S1-3 B16: over the PC record, where the PC raises Tmux's alerts and this stack's shell shows them
            tmuxWindow = (tmuxCore?.let { (core, source) -> wm.damage.core.windows.tmux.TmuxGlasses(text, p, scope, core, source) }
                ?: wm.damage.core.windows.tmux.TmuxWindow(text, p, scope)).also(shell::register)
        }
        files?.let {
            // S1-2 Q5: on the PC record through a source of this stack's own when the provider is the PC's slotted one
            // (it outlives the stack; the presenter leaves the source at the stop), else as before (a tool)
            val pc = (it as? wm.damage.core.windows.files.SlottedFiles)?.pc
            val w = if (pc != null) wm.damage.core.windows.files.FilesGlasses(text, pc.core, pc.glassesSource().also { s -> filesSource = s },
                it, scope, AwtImages(), initialBooksDir = cfg.booksDir)
            else wm.damage.core.windows.files.FilesWindow(text, it, scope, AwtImages(), initialBooksDir = cfg.booksDir)
            filesGlasses = w
            shell.register(w)
        }
        // build S1-2 Q4: over the PC record, where the PC raises Torrents' notices and this stack's shell shows them
        torrents?.let { p ->
            torrentsWindow = (torrentsCore?.let { (core, source) ->
                wm.damage.core.windows.torrents.TorrentsGlasses(text, p, scope, core, source, recordNotices = { notices != null })
            } ?: wm.damage.core.windows.torrents.TorrentsWindow(text, p, scope)).also(shell::register)
        }
        // Music (S1-4 K): the presenter over the PC record and the PC's player — it plays here while `out` names the PC,
        // and shows and drives the phone's playing through the record and the relay otherwise
        music?.let { lib -> musicPc?.let { (player, core, source) ->
            musicWindow = wm.damage.core.windows.music.MusicGlasses(text, lib, player, scope, core, source).also(shell::register)
        } }
        // Games (HOLDEM.md): pure Kotlin, no provider; S1-5 G: its world on the PC record
        gamesWindow = (gamesCore?.let { (core, source) -> wm.damage.core.windows.games.GamesGlasses(text, scope, core, source) }
            ?: wm.damage.core.windows.games.GamesWindow(text, scope)).also(shell::register)
        // Feed (FEED.md): the PC's engine, read directly
        feed?.let { p ->
            feedWindow = (feedCore?.let { (core, source) -> wm.damage.core.windows.feed.FeedGlasses(text, p, scope, core, source) }
                ?: wm.damage.core.windows.feed.FeedWindow(text, p, scope)).also(shell::register)
        }
        shell.hostSettings = listOf(
            HostSetting("Target", MODES, current = { mode }, apply = { v -> onSwitch(v) }),
        )
        keeper = ShellKeeper(shell, transport, scope, onStatus = onStatus,
            onTerminal = { reason -> Log.e("damage", "the $mode transport ended for good: $reason") })
    }

    /**
     * Build RA-1: this stack's loop watcher (`core/…/shell/LoopWatch.kt`). A stack exists only in a run's `runShell`
     * (the service's PC-direct BLE by hand, a dev session); the tools build their shells without one. Its end, after
     * the record is on disk: `Runtime.halt`, not `exitProcess` — the shutdown hook's `endOrderly` stops this stack,
     * which waits on the stuck loop, so an exit through the hooks would never finish. What brings the process back
     * (read: `/etc/init.d/damage`, OpenRC 0.63.3's `supervise-daemon.c`): `supervisor="supervise-daemon"`,
     * `respawn_delay=5`, `respawn_max=0` — the supervisor forks the command again after ANY exit of the child it did
     * not ask for (the status is only logged), 5 s plus 128 ms per recent respawn later, without a limit. The process
     * comes back as the service runs it: `--transport auto`, the data host; a PC stack driven by hand is not started
     * again (PC-direct BLE stays a manual choice). A dev session (`:desktop:run`) is not supervised: it ends, with
     * its record and its log line.
     */
    private val loopWatch = wm.damage.core.shell.LoopWatch(shell.turns, UncaughtRecord::recordOnly,
        { Runtime.getRuntime().halt(wm.damage.core.shell.LoopWatch.EXIT_STATUS) })

    fun start() {
        loopWatch.start()
        keeper.start()
    }

    suspend fun stop() {
        try {
            keeper.stop()
        } finally {
            loopWatch.close()          // RA-1: only now — a stop that waits on a stuck loop is watched until it returns
            try {
                // the providers outlive this stack: detach even when the stop
                // threw, or the leak returns on the failure path (R2-W12)
                tmuxWindow?.detach()
                notices?.detach(shell.noticeSink)   // S1-2 Q3: the process's mirror outlives this stack
                deckFetch?.detach(shell.deckSink)   // POP P6b: so does the deck fetch
                readerGlasses.detach()     // S1-1 P4: the process-wide core and source outlive this stack
                torrentsWindow?.detach()   // a leaked listener fed a dead shell's queue every poll (P1); S1-2 Q4: and the source's
                filesGlasses?.detach()     // S1-2 Q5: the presenter leaves this stack's source, which closes with it
                filesSource?.close()
                musicWindow?.detach()
                feedWindow?.detach()
                gamesWindow?.detach()      // S1-5 G: the source outlives the stack
                shell.settingsSource = null    // S1-5 S: the shell leaves Settings' source, which outlives the stack
            } finally {
                // and the stack's own resources go the same way (R3-K3): its
                // coroutines, and the BlueZ handler on the process-wide bus
                scope.cancel()
                (transport as? BlueZTransport)?.close()
            }
        }
    }

    fun statusLine(): String {
        val st = transport.state.value
        val link = if (!st.connected) "no link" else if (st.leaseHeld) "link + lease" else "link, no lease"
        val doing = st.detail.takeIf { it.isNotEmpty() }?.let { " · $it" } ?: ""
        val div = shell.lastDivergence?.let { " · DIVERGE $it" } ?: ""
        return "${st.transportName}$doing · $link · ${st.ackMsEma.toInt()} ms · ${(st.bytesPerSecEma / 1000).toInt()} K/s · " +
            "${keeper.state.name.lowercase()}: ${keeper.lastReason}$div"
    }

    companion object {
        val MODES = listOf("auto", "sim", "ble", "remote")
    }
}

private fun runShell(cfg: Config, mode: String, remoteHost: String?, preview: Boolean = true): Unit = runBlocking {
    // 0.64 (`HANDOFF.md` §75.1), FIRST, before the store, the host and any stack — no journal writer
    // and no server exists yet in this process:
    //   0. the data directory is claimed (R2, RE-3): another process holding it (the service, when
    //      this is a dev session or a stray start) ends this start here with one stderr line and
    //      exit 4 — before anything below appends to its journal, renames it or takes its record
    //   1. the uncaught-error record (on this JVM an uncaught throwable ends its thread, not the
    //      process, and an OutOfMemoryError never reaches a handler: -XX:+ExitOnOutOfMemoryError)
    //   2. the journal past 64 MiB is set aside; nothing is deleted
    //   3. the last run's record, journaled and renamed, then said once
    // Only here and in the phone's ShellService.onCreate: `--host-only` has no journal writer, and a
    // tool (`--selfcheck`, `--snapshot`, the `--*-check` entries) must never rename the service's
    // file (`tools/check_apk_wiring.py` holds the list of callers). A dev session on the real data
    // directory while the service runs is refused at step 0; with the service stopped it IS a start:
    // it rotates the journal and picks up the last run's record.
    val dataDir = Path.of(cfg.dataDir)
    InstanceLock.claimOrExit(dataDir)
    val journalFile = dataDir.resolve("journal.jsonl")
    UncaughtRecord.install(dataDir, "desktop " + (DesktopStack::class.java.getResource("/damage-build.txt")?.readText()?.trim() ?: "unstamped"))
    Journal.rotateAtStart(journalFile)
    // the start's `process` note carries the archives' count and total (R2 item 26), in both arms
    val archives = Journal.archivesSaid(journalFile)
    val installed = UncaughtRecord.installedLine()
    if (installed != null) {
        Log.i("uncaught", installed)
        Journal.appendNote(journalFile, "process", "$installed; ${journalFile.fileName}: $archives")
    } else {
        val line = "the uncaught-error record is NOT installed in this process — an uncaught error would leave no record"
        Log.e("uncaught", line)
        Journal.appendNote(journalFile, "process", "$line; ${journalFile.fileName}: $archives")
    }
    UncaughtRecord.takePending(dataDir, journalFile)?.let { Log.e("uncaught", it) }

    // the current stack: written by the switch thread, read by the EDT, the
    // replica's threads and every client — a reference with visibility.
    // NULL is a legal steady state now (§19): standby with the phone driving.
    val stackRef = java.util.concurrent.atomic.AtomicReference<DesktopStack?>(null)
    fun stack() = stackRef.get()
    // content scaling moved INTO the style transforms (Style.kt, 2026-08-31)
    // — the adapter must not scale a second time
    val text = wm.damage.core.comp.CachedText(AwtText())   // §40: every draw passes through the recorder
    val keeperStatus = java.util.concurrent.atomic.AtomicReference("starting")
    val switchNote = java.util.concurrent.atomic.AtomicReference("")
    val standbyNote = java.util.concurrent.atomic.AtomicReference("data host · probing the phone")
    val switching = java.util.concurrent.atomic.AtomicBoolean(false)
    // §19: `auto` IS the standby policy — the phone shell is primary; manual
    // modes (sim | ble | remote) disable it for the run of that mode
    val standbyOn = java.util.concurrent.atomic.AtomicBoolean(mode == "auto")

    // The ONE process-wide view store: every stack shares it. Loaded now, before the migrations read it and before
    // any stack's shell starts.
    val store = Persistence(Path.of(cfg.dataDir).resolve("state.json"))
    store.load()

    // The process-wide tmux provider: the local shell's window and the phone
    // (through the content host) both feed from it; it outlives stack switches.
    val tmuxScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val tmuxProvider = wm.damage.core.windows.tmux.LocalTmuxProvider(
        cfg.tmuxHostList(), cfg.tmuxConfig(), tmuxScope)

    // Theme icons from the desktop's own theme (2026-09-01, Papirus-Dark on
    // beardos) — one instance feeds the local shell AND the phone; a resolve
    // completing repaints whatever shell currently runs.
    val themeIcons = ThemeIcons(AwtImages(), Path.of(cfg.dataDir).resolve("icons"),
        onLoaded = { stackRef.get()?.shell?.requestRepaint() })

    // The process-wide filesystem provider: the local Files window and the
    // phone's (over the win channel) share it — trash manifest included.
    // S1-2 Q5: behind the PC's one job slot (`filesProvider` below, once the record is open)
    val filesLocal = wm.damage.core.windows.files.LocalFilesProvider(
        Path.of(cfg.booksDir), Path.of(cfg.dataDir).resolve("trash"), xdgOpen("files"), AwtImages(),
        decksDir = Path.of(cfg.dataDir).resolve("decks"))     // POP P6c: Files' `Claude` location

    // The PC always serves its library + tmux + files + icons — the
    // DATA PROVIDER role (§19.1) — whoever is driving the glasses.
    // The process-wide torrents provider (TORRENTS.md): the local window and
    // the phone's (over the win channel) share its poll loop and event log,
    // so a done-announcement is decided once
    val torrentsProvider = cfg.torrentsProvider(tmuxScope)
    // The process-wide music library (MUSIC.md): Postgres/Qdrant/the caches
    // + the media endpoint on :mediaPort; the local shell's window mirrors
    // the phone's player, the phone's library rides the win channel
    // build W (dec. B.4): one reach gate for every listener this process opens; its paced refusal lines go to
    // the log and the journal (a `reach` note)
    val reach = cfg.reachGate { line ->
        Log.w("reach", line)
        Journal.appendNote(journalFile, "reach", line)
    }
    val musicLibrary = startMusic(cfg, tmuxScope, reach)
    // The process-wide feed engine (FEED.md §3.6): the configured sources on
    // their pacer, articles ahead, strips through AWT; the local window reads
    // it directly and the phone through the window channel
    val feedEngine = cfg.feedEngine(tmuxScope)
    // build W: the process-wide alert store, the reader of his hub (it only reads) and the channel the phone
    // takes the alerts from — the same in hostOnly
    val alertStore = cfg.alertStore()
    // package E (dec. F.3): damage.phone, every change of it one log line and one journal note (`presence`)
    val phonePresence = cfg.phonePresence(tmuxScope) { line -> Journal.appendNote(journalFile, "presence", line) }
    val bastionWatcher = cfg.bastionWatcher(alertStore, tmuxScope, phonePresence)
    // package F (W-decisions G.3): the phone's reports reach damage.phone and its path signal goes back to the phone
    val bastionService = wm.damage.core.bastion.BastionService(alertStore, bastionWatcher::stateLine, tmuxScope, phonePresence)
    // build S1-1 (P2, dec. D.3): the PC's record (`record.json`, `oplog.jsonl`, the sequence file in the data
    // directory), opened here at the process start and never from a tool, and the `app` lane that serves it on the
    // content port; its failures raise built-in alerts under the alert store's reserved `record.` prefix
    val appHost = wm.damage.core.app.AppHost.atProcessStart(dataDir, tmuxScope,
        wm.damage.core.app.RecordAlerts.of(alertStore), journalFile)
    // build S1-1 (P6): the local secret (written when missing; it lets the command line act as device `local` on
    // loopback) and the device table, at this process start and never from a tool; each line a `web` journal note.
    // The `app` lane is shared by the content host and the web listener and serves the device table at full
    val web = wm.damage.core.web.WebAccess.atProcessStart(dataDir) { line ->
        Log.i("web", line)
        Journal.appendNote(journalFile, "web", line)
    }
    val appNet = wm.damage.core.app.AppNet(appHost, devices = web.core)
    // build S1-2 (Q3): the notice record's raiser at this process start (Quiet hours read from the record's Global row
    // at each raise, S1-5 S; a raise the log did not take is sent again on the record's tick and said if the process stops
    // first), and the PC's notice mirror, before any core can raise: it outlives every stack, each stack's shell its
    // sink while it runs; its ops are the PC shell's (device `local`), its cursor in memory (`shell.state` restores
    // what was shown)
    // build S1-5 (S): Settings' values from before the conversion become record items where the record holds none
    // (before anything reads them: the notice raiser's Quiet hours below and every stack's shell), then the source every
    // stack's shell reads and writes its settings through (device `local`)
    wm.damage.core.shell.SettingsMigration.onHost(appHost, store) { line -> Journal.appendNote(journalFile, "migrate", line) }
    val settingsSource = wm.damage.core.app.LocalWindowSource(wm.damage.core.shell.SettingsCore(),
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    val noticeCore = wm.damage.core.app.NoticeCore.atProcessStart(appHost,
        { wm.damage.core.shell.SettingsCore.onHost(appHost).quietHours }, journalFile)
    val decks = deckParts(appNet, appHost, noticeCore, dataDir, text::covers) { line -> Journal.appendNote(journalFile, "decks", line) }
    // POP P6b (D209 ruling 2): the PC's own shells fetch a deck's card from this process's store, off their loops
    val deckFetch = wm.damage.core.app.DeckFetch.local(decks::describe)
    val noticeMirror = wm.damage.core.app.NoticeMirror(
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()),
        say = { line -> Log.i("notices", line); Journal.appendNote(journalFile, "notices", line) })
    Log.i("damage", "the notice record: ${noticeCore.window} raised on the PC, mirrored to every stack")
    // build S1-1: Reader's core on the record, and the source every stack's glasses presenter reads (device `local`)
    // build S1-1 (P5): with the PC's reader index, as in host-only (its first scan here, the index walked after it)
    val readerCore = wm.damage.core.windows.reader.ReaderCore(LocalContent(Path.of(cfg.booksDir)), tmuxScope,
        wm.damage.core.windows.reader.ReaderIndex(dataDir.resolve("reader-index.json"), tmuxScope))
    readerCore.refreshLibrary()
    val readerSource = wm.damage.core.app.LocalWindowSource(readerCore,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    // build S1-2 (Q4): Torrents' parts on the lane and its notices (`torrentsParts`), and the source every stack's
    // glasses presenter reads (device `local`)
    val torrentsScopes = torrentsParts(appNet, appHost, torrentsProvider, noticeCore)
    val torrentsSource = wm.damage.core.app.LocalWindowSource(torrentsScopes.core,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    // build S1-3 (B7, B16): Feed's parts and notices (`feedParts`), and the source every stack's glasses read
    val feedScopes = feedParts(appNet, appHost, feedEngine, noticeCore)
    val feedSource = wm.damage.core.app.LocalWindowSource(feedScopes.core,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    // build S1-3 (B15, B16): Tmux's parts on the lane and its alerts (`tmuxParts`), and the source every stack's glasses
    // presenter reads (device `local`)
    val tmuxScopes = tmuxParts(appNet, appHost, tmuxProvider, noticeCore)
    val tmuxSource = wm.damage.core.app.LocalWindowSource(tmuxScopes.core,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))
    // build S1-4 (K): Music's state from before its conversion (a `migrate` note), then its parts: the PC's player on the
    // record as host `pc` (its decisions `music` notes), the relay to the phone's player, the door for the phone's verbs;
    // every stack's glasses presenter reads the same source and drives the same player
    val musicParts = musicLibrary?.let { lib ->
        wm.damage.core.windows.music.MusicMigration.onHost(appHost, store) { line -> Journal.appendNote(journalFile, "migrate", line) }
        musicParts(cfg, appNet, appHost, lib, noticeCore) { line -> Journal.appendNote(journalFile, "music", line) }
    }
    // build S1-5 (G): Games' world and rows from before its conversion (a `migrate` note), before any presenter reads
    // them; then its card on Main, and the source every stack's glasses presenter reads (device `local`)
    wm.damage.core.windows.games.GamesMigration.onHost(appHost, store) { line -> Journal.appendNote(journalFile, "migrate", line) }
    val gamesCore = gamesParts(appNet, appHost)
    val gamesSource = wm.damage.core.app.LocalWindowSource(gamesCore,
        wm.damage.core.app.HostBackend(appHost, wm.damage.core.app.Peer.LOCAL.device, wm.damage.core.app.OpQueue.newStream()))

    // build S1-2 (Q5): Files on the PC record: the one job slot every PC caller meets (every stack's glasses, the
    // phone's glasses through the window channel, the web's program ops), its scopes, ops, blobs and card on the lane;
    // each stack's presenter reads Files' records through a source of its own (`SlottedFiles.pc`)
    val shellUploads = webUploads(cfg) { line ->
        Log.i("uploads", line)
        Journal.appendNote(journalFile, "uploads", line)
    }
    val filesPc = wm.damage.core.windows.files.FilesPc(appHost, filesLocal, cfg.booksDir, shellUploads, FilesThumbs::jpeg)
    filesPc.serveOn(appNet)
    val filesProvider = filesPc.slotted

    val health = startHealth(appNet, appHost, noticeCore, bastionWatcher, alertStore, readerCore, dataDir, tmuxScope)   // R-b H1
    val host = ContentHostServer(LocalContent(Path.of(cfg.booksDir)), cfg.contentPort, cfg.token,
        tmux = tmuxProvider,
        win = mapOf("files" to wm.damage.core.windows.files.FilesService(filesProvider),
            "torrents" to wm.damage.core.windows.torrents.TorrentsService(torrentsProvider),
            "feed" to wm.damage.core.windows.feed.FeedService(feedEngine),
            "bastion" to bastionService) +
            (musicParts?.let { mapOf("music" to it.service) } ?: emptyMap()),
        icons = themeIcons, reach = reach, app = appNet, localSecret = web::localSecret)
    // §72: a busy port is retried on pacing until it frees (the stuck 10-20 JVM held all four
    // on 2026-11-07, and the instance started beside it served nothing while "started")
    val hostBound = java.util.concurrent.atomic.AtomicBoolean(false)
    try {
        if (bindOrRetry(this, "content host", cfg.contentPort, onBound = { hostBound.set(true) }) { host.start() })
            hostBound.set(true)
    } catch (e: Exception) {
        Log.e("damage", "content host failed to start on :${cfg.contentPort}", e)
    }
    startSetup(cfg, this, reach)
    // build S1-2 (Q2): the uploads a window's `upload` op mints, at this process start (a temp file a stopped process
    // left is deleted, each an `uploads` journal note; Q5: made above, with Files; Files' blobs beside Reader's)
    startWeb(cfg, this, reach, web, appNet, appHost, readerCore, phonePresence, shellUploads,
        blobs = mapOf(wm.damage.core.windows.files.FilesBlobs.PREFIX to filesPc.blobs,
            wm.damage.core.windows.feed.FeedBlobs.PREFIX to feedScopes.blobs))
    bastionWatcher.start()
    phonePresence.start()
    cfg.nightlyCopy(alertStore, tmuxScope).also(health::copy)?.start()

    lateinit var build: (String) -> DesktopStack
    // ONE mutation path for the running stack, shared by manual switches and
    // the standby policy. next == null tears down with no replacement (the
    // handback: the lease fails open and the phone's keeper reconnects).
    fun swapStack(next: String?, why: String) {
        if (!switching.compareAndSet(false, true)) {
            // a concurrent switch owns the slot — SAY the drop (R3#7): the
            // standby loop re-probes and retries by itself; a manual mode
            // change needs the operator to see it was not taken
            Log.w("damage", "switch to ${next ?: "standby"} dropped — another switch is in progress ($why)")
            return
        }
        Thread({
            try {
                // build the new stack FIRST: a mode this machine cannot build
                // (no BlueZ, say) must leave the running one driving
                val s = next?.let { build(it) }
                val old = stackRef.get()
                try {
                    runBlocking { old?.stop() }
                } catch (e: Exception) {
                    // the old stack's stop failing must not leave the NEW one unstarted
                    Log.e("damage", "the ${old?.mode} stack did not stop cleanly: ${e.message}", e)
                }
                stackRef.set(s)
                switchNote.set("")
                if (old != null || s != null)
                    Log.i("damage", "stack: ${old?.mode ?: "none"} → ${s?.mode ?: "none"} ($why)")
                s?.start()
            } catch (e: Exception) {
                Log.e("damage", "switch to ${next ?: "standby"} failed — the current stack keeps driving", e)
                switchNote.set("switch to ${next ?: "standby"} failed: ${e.message}")
            } finally {
                switching.set(false)
            }
        }, "damage-switch").start()
    }
    fun switchTo(next: String) {
        if (next == "auto") {
            if (standbyOn.compareAndSet(false, true))
                swapStack(null, "auto = standby (§19): the phone shell is primary")
            return
        }
        standbyOn.set(false)
        if (next == stack()?.mode) return
        swapStack(next, "manual mode")
    }
    build = { m -> DesktopStack(cfg, m, remoteHost, text, onStatus = { keeperStatus.set(it) },
        onSwitch = { switchTo(it) }, tmux = tmuxProvider, sharedStore = store,
        files = filesProvider, themeIcons = themeIcons, torrents = torrentsProvider, music = musicLibrary, feed = feedEngine,
        reader = readerCore to readerSource, notices = noticeMirror, deckFetch = deckFetch, torrentsCore = torrentsScopes.core to torrentsSource,
        feedCore = feedScopes.core to feedSource, tmuxCore = tmuxScopes.core to tmuxSource,
        musicPc = musicParts?.let { Triple(it.player, it.core, it.source) }, gamesCore = gamesCore to gamesSource,
        settingsSource = settingsSource) }

    if (mode != "auto") {
        val first = build(mode)
        stackRef.set(first)
        first.start()
    }

    // THE STANDBY LOOP (§19.2; build W, R6 §5, the lead's decision A.9). In `auto` the PC is the data
    // host and never takes the glasses: PC-direct BLE is manual (`--transport ble`, the replica probe
    // `drive=ble`, the Target row). The loop probes the phone's seam on pacing for the status line and
    // "the phone is back"; the one thing it may do is stop a PC stack found up in `auto` (a manual stack
    // whose stop was dropped by a switch already in progress). StandbyPolicy.step decides, and its Action
    // has no member that starts a stack. A manual stack is never probed for.
    // Never closed: it holds the file open for the life of the process. Were a second process on
    // this data directory to set the file aside at its start, these notes would follow the bytes
    // into the archive until this process ends (`Journal.rotateAtStart`). The daily setup never
    // runs two (the service is stopped before a dev session).
    val standbyJournal = Journal(Path.of(cfg.dataDir).resolve("journal.jsonl"))
    launch(Dispatchers.IO) {
        var state = StandbyPolicy.State()
        while (isActive) {
            val standby = standbyOn.get()
            if (standby && !hostBound.get()) {
                // another instance holds the content port (R3#8): it probably runs this loop too
                standbyNote.set(StandbyPolicy.PORT_BUSY)
            } else {
                val r = if (standby) wm.damage.core.transport.SeamProbe.probe(
                    remoteHost ?: cfg.phoneHost, cfg.transportPort, cfg.token) else null
                val step = StandbyPolicy.step(r?.let { StandbyPolicy.phoneOf(it) }, state, standby,
                    stackHeld = stack() != null,
                    detail = (r as? wm.damage.core.transport.SeamProbe.Result.Reachable)?.detail ?: "",
                    probeMs = STANDBY_PROBE_MS)
                state = step.state
                val a = step.action
                for (line in a.said) {
                    Log.i("damage", line)
                    standbyJournal.note("keeper", line)
                }
                if (standby) standbyNote.set(a.status)
                when (a) {
                    is StandbyPolicy.Action.Narrate -> {}
                    // a switch in progress owns the slot (swapStack says the drop): the next probe asks again
                    is StandbyPolicy.Action.Handback -> if (!switching.get() && standbyOn.get()) {
                        Log.w("damage", a.stopping)
                        standbyJournal.note("keeper", a.stopping)
                        swapStack(null, "auto never drives: the PC stack left up is stopped")
                    }
                }
            }
            delay(STANDBY_PROBE_MS)      // pacing between probes, not a timeout
        }
    }
    // an orderly end — the window's close button, Ctrl-C, a signal: the shell
    // saves its state and the transport releases the display
    val ending = java.util.concurrent.atomic.AtomicBoolean(false)
    val ended = java.util.concurrent.CountDownLatch(1)
    fun endOrderly() {
        if (!ending.compareAndSet(false, true)) {
            ended.await()           // a second close / a signal during the stop waits for it
            return
        }
        try { runBlocking { stack()?.stop() } } catch (e: Exception) { Log.w("damage", "stop at exit: ${e.message}") }
        finally {
            endMusic(musicParts, appHost)             // S1-4 K: the PC's place written, its player program stopped
            ended.countDown()
        }
    }
    Runtime.getRuntime().addShutdownHook(Thread({ endOrderly() }, "damage-shutdown"))

    fun note(): String = listOfNotNull(
        switchNote.get().ifEmpty { null },
        stack()?.shell?.lastDivergence?.let { "DIVERGE $it" },
    ).joinToString(" · ")
    // in standby with no stack, the status IS the standby narration
    fun statusText(): String {
        val base = stack()?.statusLine()
            ?: if (standbyOn.get()) standbyNote.get() else keeperStatus.get()
        val n = switchNote.get()
        return if (n.isEmpty()) base else "$n · $base"
    }
    // the 1x preview with mouse, on whatever the current stack mirrors
    if (preview) {
        Preview.show({ stack()?.transport?.mirror }, { t -> stack()?.transport?.injectInput(t) },
            { statusText() },
            onClose = { endOrderly(); kotlin.system.exitProcess(0) },
            onText = { line -> stack()?.transport?.injectText(line) })
    } else {
        Log.i("damage", "running WITHOUT the preview window (--no-preview): the phone screen and " +
            "the browser replica are the views; stop with SIGTERM (the shutdown hook saves state)")
    }
    /** Build W (R6 §5, the lead's decision A.9): the replica probe `drive=ble|auto` — PC-direct BLE by hand, and back
     *  to the data host. Offered BEFORE the shell and the transport see a probe; every use is journaled. */
    fun driveProbe(v: String) {
        val m = StandbyPolicy.driveOf(v)
        if (m == null) {
            Log.w("damage", "probe drive=$v: not a mode this probe takes (ble | auto)")
            standbyJournal.note("keeper", "drive=$v refused: the probe takes ble or auto")
            return
        }
        val line = if (m == "ble") "drive=ble (replica probe): PC-direct BLE by hand — the PC drives until drive=auto"
            else "drive=auto (replica probe): back to the data host — the phone drives"
        Log.i("damage", line)
        standbyJournal.note("keeper", line)
        switchTo(m)
    }
    // the browser replica on the tailnet
    val replica = ReplicaServer(cfg.replicaPort, cfg.token, { stack()?.transport?.mirror }, {
        val st = stack()?.transport?.state?.value
        ReplicaServer.Status(
            transport = st?.transportName ?: "none",
            connected = st?.connected ?: false, started = st?.started ?: false, leaseHeld = st?.leaseHeld ?: false,
            ackMs = st?.ackMsEma?.toInt() ?: 0, bytesPerSec = st?.bytesPerSecEma?.toInt() ?: 0,
            driver = stack()?.let { "PC shell (${it.mode})" }
                ?: if (standbyOn.get()) "data host (phone drives)" else "none",
            note = note().ifEmpty { statusText() },
        )
    }, onInput = { t -> stack()?.transport?.injectInput(t) },
        onText = { line -> stack()?.transport?.injectText(line) },
        // 0.64: a probe is offered to the SHELL first (`rest=on|off` is its own, `Shell.devProbe`), then
        // to the transport; with no stack (standby, the phone drives) neither exists to take it
        onProbe = { n, v -> if (n == "drive") driveProbe(v)
            else stack()?.let { if (!it.shell.devProbe(n, v)) it.transport.devProbe(n, v) }
            ?: Log.w("damage", "probe $n=$v: no shell stack on this host (the phone drives)") },
        journalPath = { Path.of(cfg.dataDir).resolve("journal.jsonl") }, reach = reach)
    try {
        bindOrRetry(this, "browser replica", cfg.replicaPort) { replica.start() }   // §72
    } catch (e: Exception) {
        Log.e("damage", "browser replica failed to start on :${cfg.replicaPort}", e)
    }

    Log.i("damage", if (mode == "auto")
        "data host up (auto: the phone drives; PC-direct BLE only by --transport ble or drive=ble) — content on :${cfg.contentPort}, probing ${remoteHost ?: cfg.phoneHost}:${cfg.transportPort}"
    else
        "shell up in $mode mode — books from ${cfg.booksDir}, journal in ${cfg.dataDir}")
    Log.i("damage", "preview: wheel/click/right-click/hold = ring · Tab lens · B both")
    // the token's value is never written here (R2, RE-8: a config secret is never displayed; damage.log
    // is 0644 and the log ring is served) — the line says where it is; tools/lint.py SEC001 holds it
    Log.i("damage", "browser replica: http://<this-host>:${cfg.replicaPort}/?token=… (the token is in ${Config.path()})")
    kotlinx.coroutines.awaitCancellation()
}

/** The data host's probe pacing (§19.2): how often `auto` asks the phone's seam how it is, for the status line
 *  and "the phone is back". Since build W nothing is claimed on an answer (StandbyPolicy). */
private const val STANDBY_PROBE_MS = 5_000L
/** §72: pacing between attempts to bind a busy port. */
private const val BIND_RETRY_MS = 5_000L

