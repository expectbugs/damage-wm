package wm.damage.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import android.os.Binder
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.app.AppClient
import wm.damage.core.app.AppHost
import wm.damage.core.app.CoreExecutor
import wm.damage.core.app.PhoneHealth
import wm.damage.core.app.WorkingCopy
import wm.damage.core.bastion.AlertAckDoor
import wm.damage.core.bastion.AlertDelivery
import wm.damage.core.bastion.AlertRecord
import wm.damage.core.bastion.AlertState
import wm.damage.core.bastion.BastionRows
import wm.damage.core.bastion.FilePlaceStore
import wm.damage.core.bastion.HomeWatch
import wm.damage.core.bastion.PhoneAlerts
import wm.damage.core.bastion.PlaceWatch
import wm.damage.core.bastion.RemoteBastion
import wm.damage.core.bastion.Severity
import wm.damage.core.comp.Journal
import wm.damage.core.net.ReachGate
import wm.damage.core.net.Side
import wm.damage.core.content.RemoteContent
import wm.damage.core.replica.ReplicaServer
import wm.damage.core.shell.Chrome
import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.shell.ShellKeeper
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.LensPanels
import wm.damage.core.transport.RemoteTransportServer
import wm.damage.core.transport.SimTransport
import wm.damage.core.transport.Transport
import wm.damage.core.util.Log
import wm.damage.core.util.UncaughtRecord
import wm.damage.core.windows.reader.ReaderWindow
import wm.damage.core.windows.tmux.RemoteTmuxProvider
import wm.damage.core.windows.tmux.TmuxWindow

/**
 * The phone's Damage process — DESIGN.md §10.1 rows 1 and 2: transport + shell
 * on the phone, content from the PC when reachable, cached when not. A
 * foreground service (the G2CC v0.7 lesson: backgrounded processes lose BLE
 * and network liveness, and the FB lease fails OPEN).
 *
 * The finishing build (HANDOFF.md §8.2 "Phone"):
 *  - the shell runs under a [ShellKeeper]: a link end restarts the session,
 *    forever, with no timeouts; a capability refusal (not the CFW) is terminal
 *    for the GLASSES target — the stack falls back to the simulator so the
 *    on-screen replica keeps working, and a persistent notification says so;
 *  - the transport SEAM SERVER lets a PC shell claim this transport ("both
 *    able to take over"): a claim PAUSES the keeper (blocking, so the remote
 *    start cannot overlap the local shell's stop) and a release RESUMES it;
 *  - the on-screen replica draws the transport's [mirror] — exact for both
 *    targets, and correct while a PC drives; touch enters through
 *    [Transport.injectInput] so it reaches whichever shell drives;
 *  - the display target (SIM / GLASSES) is switchable from the control strip
 *    and from a Settings row, persisted in [Prefs]; the default stays SIM
 *    until Adam flips it after flashing.
 */
class ShellService : Service() {

    inner class LocalBinder : Binder() {
        val service: ShellService get() = this@ShellService
    }

    private val binder = LocalBinder()
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Bumps every time the stack rebuilds — the activity re-attaches its
     *  LensView when this changes (a stale view held a stale mirror before). */
    @Volatile var stackGeneration = 0
        private set

    /** What the phone screen draws: the running transport's mirror. */
    @Volatile var mirror: LensPanels? = null
        private set
    @Volatile var transport: Transport? = null
        private set
    @Volatile var shell: Shell? = null
        private set
    @Volatile private var keeper: ShellKeeper? = null     // read by isRunning() off the rebuild thread
    /** Build RA-1: the running stack's loop watcher (`core/…/shell/LoopWatch.kt`); closed after its shell stopped. */
    private var loopWatch: wm.damage.core.shell.LoopWatch? = null
    private var seamServer: RemoteTransportServer? = null
    private var replica: ReplicaServer? = null
    private var tmuxProvider: RemoteTmuxProvider? = null
    private var filesProvider: wm.damage.core.windows.files.RemoteFilesProvider? = null
    private var torrentsProvider: wm.damage.core.windows.torrents.RemoteTorrentsProvider? = null
    private var feedProvider: wm.damage.core.windows.feed.FeedProvider? = null
    private var musicLibrary: wm.damage.core.windows.music.RemoteMusicLibrary? = null
    private var musicPlayer: wm.damage.phone.music.AndroidMusicPlayer? = null
    /** S1-4 K: Music's source on the working copy (the player's and every stack's presenter's), and this stack's
     *  presenter (detached at the stack's stop; the player and library live with the service, ruling 9). */
    private var musicSource: wm.damage.core.app.LocalWindowSource? = null
    private var musicGlasses: wm.damage.core.windows.music.MusicGlasses? = null
    private var remoteIcons: RemoteIcons? = null
    /** Build W, package D: the bus watcher's phone side, per stack. [remoteBastion] is read by the Acknowledge
     *  button's intent on the main thread ([onStartCommand]), hence volatile. */
    @Volatile private var remoteBastion: RemoteBastion? = null
    private var netState: NetState? = null
    private var homeWatchJob: Job? = null
    /** Build W, package F: presence from the phone's own position, per stack (its updates stop in [stopStack]). */
    private var placeWatch: PlaceWatch? = null
    private var placeJob: Job? = null
    /** Build S1-1, P3 (`CONTRACT.md` §2.2, §9.6): the phone's core executor, its working copy of the PC's record and
     *  the `app` lane that feeds it — built once in [onCreate], kept across stack rebuilds (the per-stack [scope] is
     *  cancelled at each), closed at the end of [onDestroy]. No window reads the copy yet (Reader does from P4). */
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var coreExecutor: CoreExecutor? = null
    @Volatile private var workingCopy: WorkingCopy? = null
    /** R-b H2: the phone's half of the health view, with the working copy (its sentence joins [displayStatus]). */
    @Volatile private var phoneHealth: PhoneHealth? = null
    /** The PC's address, port and credential the app lane was built with: a stack built with others reconnects it. */
    private var appLink: Triple<String, Int, String>? = null
    /** S1-1 P4: Reader's source over the working copy and its presenter, built per stack, closed in [stopStack]. */
    private var readerSource: wm.damage.core.app.LocalWindowSource? = null
    /** S1-2 Q5: the stack's Files presenter and its source on the working copy (closed at the stack's stop). */
    private var filesGlasses: wm.damage.core.windows.files.FilesGlasses? = null
    private var filesSource: wm.damage.core.app.LocalWindowSource? = null
    private var readerGlasses: wm.damage.core.windows.reader.ReaderGlasses? = null
    /** Build S1-2 Q4: Torrents' presenter over the working copy and its source (the copy outlives the stack). */
    private var torrentsSource: wm.damage.core.app.LocalWindowSource? = null
    private var torrentsGlasses: wm.damage.core.windows.torrents.TorrentsGlasses? = null
    /** Build S1-3 B16: Feed's presenter over the working copy and its source (the copy outlives the stack). */
    private var feedSource: wm.damage.core.app.LocalWindowSource? = null
    private var feedGlasses: wm.damage.core.windows.feed.FeedGlasses? = null
    private var gamesSource: wm.damage.core.app.LocalWindowSource? = null
    private var gamesGlasses: wm.damage.core.windows.games.GamesGlasses? = null
    /** Build S1-5 S: Settings' source over the working copy (the copy outlives the stack; the shell leaves it at the stop). */
    private var settingsSource: wm.damage.core.app.LocalWindowSource? = null
    /** Build S1-3 B16: Tmux's presenter over the working copy and its source (the copy outlives the stack). */
    private var tmuxSource: wm.damage.core.app.LocalWindowSource? = null
    private var tmuxGlasses: wm.damage.core.windows.tmux.TmuxGlasses? = null
    /** Build S1-2 Q3: the phone's notice mirror over the working copy, built with it and kept across stacks (each
     *  stack's shell its sink while it runs; held while no session runs); closed with the copy. */
    @Volatile private var noticeMirror: wm.damage.core.app.NoticeMirror? = null
    /** POP P6b: the deck cards a notice names, fetched over the working copy's lane (it outlives stacks, as the mirror). */
    @Volatile private var deckFetch: wm.damage.core.app.DeckFetch? = null
    @Volatile var remoteDriving = false
        private set
    @Volatile var statusLine: String = "starting"
        private set

    /** The target the running stack was built for (may be SIM after a
     *  terminal refusal even though Prefs still say GLASSES). */
    @Volatile var runningTarget: Prefs.Target = Prefs.Target.SIM
        private set

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onCreate() {
        super.onCreate()
        // NO SILENT FAILURES needs a sink on this platform: everything reaches
        // logcat, and errors reach the person (§9.3), rate-limited per tag so
        // a repeating error is one notification, not a stream
        val sink = Log.Sink { level, tag, message ->
            val prio = when (level) {
                Log.Level.DEBUG -> android.util.Log.DEBUG
                Log.Level.INFO -> android.util.Log.INFO
                Log.Level.WARN -> android.util.Log.WARN
                Log.Level.ERROR -> android.util.Log.ERROR
            }
            android.util.Log.println(prio, "damage/$tag", message)
            if (level == Log.Level.ERROR) {
                // one notice per distinct error per 10 s: keyed on the message
                // with its numbers removed, so a repeat collapses but a
                // different error under the same tag still shows (round 3,
                // b3-4); entries older than the gap are dropped and a tag gets
                // at most ERROR_NOTICES_PER_TAG notices per gap — a burst of
                // distinct texts (paths, ids) stays in logcat (round 4, R4-6).
                // Only notices actually shown count toward the cap, so a
                // sustained burst frees a slot as each shown one ages out and
                // a new error is never hidden for the burst's whole length
                // (round 5, R5-5)
                val key = tag + "|" + message.replace(Regex("[0-9]+"), "#")
                val now = System.currentTimeMillis()
                errorsSeen.entries.removeIf { now - it.value.at > ERROR_NOTICE_GAP_MS }
                if (!errorsSeen.containsKey(key)) {
                    val shownForTag = errorsSeen.entries.count { it.key.startsWith("$tag|") && it.value.notified }
                    val notify = shownForTag < ERROR_NOTICES_PER_TAG
                    if (errorsSeen.putIfAbsent(key, ErrorSeen(now, notify)) == null) {
                        if (notify) errorNotice(tag, message)
                        else android.util.Log.w("damage/service",
                            "error notices for '$tag' capped at $ERROR_NOTICES_PER_TAG per ${ERROR_NOTICE_GAP_MS / 1000} s — the rest are in logcat")
                    }
                }
            }
        }
        logSink = sink
        Log.addSink(sink)      // removed at the END of this instance's shutdown (onDestroy)
        // build Q (L): every line also goes to its day's file, kept 10 days (`DayLog`). Once per PROCESS, never
        // removed: `Log` is process-wide, and one writer per file (a service recreated in the same process keeps it)
        if (dayLog == null) dayLog = wm.damage.core.util.DayLog(filesDir.toPath().resolve(LOG_DIR)).also { Log.addSink(it) }
        // stage BW (Part E item 1): the phone's link notices, recorded for the process's life — once per process, after
        // the sink (its lines reach the log); each BLE transport reads the record (`LinkNotices.watch`)
        LinkNotices.install(this) { Prefs(applicationContext).let { BleTransport.Remembered(it.leftAddress, it.leftName, it.rightAddress, it.rightName) } }
        // the connectedDevice type ONLY at start: Android 15 refuses a service
        // started from BOOT_COMPLETED whose types include mediaPlayback; that
        // type is added when playback engages (review 2026-09-02)
        startForeground(NOTIF_ID, buildNotification("Damage shell starting"),
            android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        // APK 0.64 (`HANDOFF.md` §75.1). The order is the design, and `tools/check_apk_wiring.py`
        // reads it: after the sink (a rotation that fails raises its notice), before the first
        // Shell and the replica (no writer and no fetch exists yet in this process) —
        //   1. the journal past 64 MiB is set aside; nothing is deleted
        //   2. whether the uncaught-error record is in place, said at every start
        //   3. the last run's record is journaled and renamed BEFORE the stack is built, so a
        //      start that fails again still leaves the earlier record said
        //   4. Android's own account of why earlier processes ended (memory, a native fault, a
        //      stall and a force stop raise no throwable: only this sees them)
        //   5. the stack; and only then the last run's line, so that it takes the existing error
        //      path (verdict 21): the phone when `Phone notifications` is on — and a `process`
        //      fault on the glasses through the running shell, whatever `Notify · Damage` says
        //      (0.65 P7 item 2; with that row off it was a log line and a journal note).
        //   R2 (review 1b RF-9; insurance — each step catches its own Exception and no throw is
        //   known): steps 1-4 sit in one catch of anything but a VM error, said at ERROR (the sink
        //   above raises the phone's error notice), and the stack starts all the same — a fault
        //   here would otherwise end every launch with nothing readable.
        val dir = filesDir.toPath()
        val journalFile = dir.resolve("journal.jsonl")
        // build C1-P R1 §1: the last run ended on an uncaught error — read from the file before the pickup takes it (the
        // pickup returns null on its "the same again" path, which a start loop is); the first stack steps a stored C1
        // ladder stage down to 0. Outside the try: a step below that fails must not leave it unread
        val lastRunEndedByError = UncaughtRecord.isPending(dir)
        var lastRun: String? = null
        try {
            Journal.rotateAtStart(journalFile)
            // the start's `process` note carries the archives' count and total (R2 item 26), in both arms
            val archives = Journal.archivesSaid(journalFile)
            val installed = UncaughtRecord.installedLine()
            if (installed != null) {
                Log.i("uncaught", installed)
                Journal.appendNote(journalFile, "process", "$installed; ${journalFile.fileName}: $archives")
            } else {
                val why = DamageApp.installFailure?.let { "its install failed: $it" } ?: "DamageApp did not run"
                val line = "the uncaught-error record is NOT installed in this process ($why) — an uncaught error would leave no record"
                Log.e("uncaught", line)
                Journal.appendNote(journalFile, "process", "$line; ${journalFile.fileName}: $archives")
            }
            lastRun = UncaughtRecord.takePending(dir, journalFile)
            journalEarlierExits(journalFile)
        } catch (t: Throwable) {
            if (t is VirtualMachineError) throw t
            Log.e("process", "a start step before the stack did not finish (the journal's rotation, the record's " +
                "line, the last run's pickup or the earlier exits) — the stack starts all the same", t)
        }
        // S1-1 P3: before the first stack, so the stack finds the copy (and reconnects its lane if the PC moved)
        startWorkingCopy(dir, journalFile)
        // S1-4 K (ruling 9): the music player lives with the service, on the copy; no stack build reaches it
        startMusicPlayer(dir, journalFile)
        try {
            startStack(Prefs(this).target, c1StepDown = lastRunEndedByError)
        } finally {
            // 0.65 P7 item 2: logged as before (the sink's path: the phone's notification when `Phone notifications`
            // is on, else the WM's courtesy notice), then raised on the glasses as a `process` fault — shown whatever
            // `Notify · Damage` says, like the shell's other failure reports. No shell (a stack that did not build):
            // the log line's phone notification is the one channel, as before.
            lastRun?.let { Log.e("uncaught", it); shell?.raiseHostFault("process", it) }
        }
    }

    /**
     * Android's own record of why this app's earlier processes ended, journaled once each as a
     * `process` note (APK 0.64). The uncaught-error record sees a throwable; the system ending the
     * process for memory, a native fault, a stall or a force stop raises none, and on 2026-11-04
     * nothing could say which of those it had been (`HANDOFF.md` §71). Read-only, no permission.
     * `lastExitSeen` (a preference) is the newest entry already journaled; it moves only past an
     * entry whose note landed, so one that could not be written is journaled by the next start.
     */
    private fun journalEarlierExits(journalFile: java.nio.file.Path) {
        try {
            val am = getSystemService(android.app.ActivityManager::class.java)
            val prefs = getSharedPreferences("damage", Context.MODE_PRIVATE)
            val seen = prefs.getLong("lastExitSeen", 0L)
            val stamp = java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm:ss")
            var newest = seen
            for (x in am.getHistoricalProcessExitReasons(packageName, 0, 5).filter { it.timestamp > seen }.sortedBy { it.timestamp }) {
                val at = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(x.timestamp), java.time.ZoneId.systemDefault())
                val line = ("an earlier process ended: ${exitReason(x.reason)} at ${at.format(stamp)} " +
                    "(status ${x.status}, importance ${x.importance}, rss ${x.rss} kB) ${x.description ?: ""}").trimEnd()
                Log.i("process", line)
                if (!Journal.appendNote(journalFile, "process", line)) break
                newest = x.timestamp
            }
            if (newest != seen) prefs.edit().putLong("lastExitSeen", newest).apply()
        } catch (e: Exception) {
            Log.w("process", "Android's record of earlier process ends could not be read: ${e::class.simpleName}: ${e.message}")
        }
    }

    /** `ApplicationExitInfo`'s reason by the SDK's own constant names. */
    private fun exitReason(n: Int): String = when (n) {
        android.app.ApplicationExitInfo.REASON_UNKNOWN -> "UNKNOWN"
        android.app.ApplicationExitInfo.REASON_EXIT_SELF -> "EXIT_SELF"
        android.app.ApplicationExitInfo.REASON_SIGNALED -> "SIGNALED"
        android.app.ApplicationExitInfo.REASON_LOW_MEMORY -> "LOW_MEMORY"
        android.app.ApplicationExitInfo.REASON_CRASH -> "CRASH"
        android.app.ApplicationExitInfo.REASON_CRASH_NATIVE -> "CRASH_NATIVE"
        android.app.ApplicationExitInfo.REASON_ANR -> "ANR"
        android.app.ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "INITIALIZATION_FAILURE"
        android.app.ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "PERMISSION_CHANGE"
        android.app.ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "EXCESSIVE_RESOURCE_USAGE"
        android.app.ApplicationExitInfo.REASON_USER_REQUESTED -> "USER_REQUESTED"
        android.app.ApplicationExitInfo.REASON_USER_STOPPED -> "USER_STOPPED"
        android.app.ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "DEPENDENCY_DIED"
        android.app.ApplicationExitInfo.REASON_OTHER -> "OTHER"
        android.app.ApplicationExitInfo.REASON_FREEZER -> "FREEZER"
        android.app.ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE -> "PACKAGE_STATE_CHANGE"
        android.app.ApplicationExitInfo.REASON_PACKAGE_UPDATED -> "PACKAGE_UPDATED"
        else -> "reason $n"
    }

    /** An error text seen within the gap: when, and whether it raised a notice. */
    private class ErrorSeen(val at: Long, val notified: Boolean)
    private val errorsSeen = java.util.concurrent.ConcurrentHashMap<String, ErrorSeen>()
    private var logSink: Log.Sink? = null

    /** The status the screen and the notification show: the keeper's last
     *  transition plus what the transport is doing right now ("scanning for
     *  the remembered pair", "connecting RIGHT", ...). */
    fun displayStatus(): String {
        val d = transport?.state?.value?.detail?.takeIf { it.isNotEmpty() }
        val s = if (d == null) statusLine else "$statusLine · $d"
        // R-b H2: the worst health line's sentence, while something is wrong
        val h = phoneHealth?.view?.sentence.orEmpty()
        return if (h.isEmpty()) s else "$s · $h"
    }

    /** PARTIAL_WAKE_LOCK while a GLASSES stack runs (whoever the driver is —
     *  the lease renewal is OURS even when a PC shell drives over the seam).
     *  The FGS type stops process termination but NOT Doze CPU throttling: G2CC
     *  measured delay() ticks gapping 13-28 s on a 10 s cadence without one
     *  (their ConnectionService, the factory finding), and the FB lease
     *  renews every 45 s against a 90 s fail-open expiry — a throttled
     *  renewal loop hands the screen back to stock LVGL in a pocket. */
    private var wakeLock: PowerManager.WakeLock? = null

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        try {
            wakeLock = getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "damage:transport")
                ?.apply { setReferenceCounted(false); acquire() }
            Log.i("service", "wake lock acquired (glasses stack): held=${wakeLock?.isHeld}")
        } catch (e: Exception) {
            Log.e("service", "wake lock acquire failed — Doze may throttle the lease renewals", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            wakeLock?.let { if (it.isHeld) it.release() }
        } catch (e: Exception) {
            Log.w("service", "wake lock release: ${e.message}")
        }
        wakeLock = null
    }

    /**
     * Build RA-1: the loop watcher's end — after the record is on disk, this process ends itself so the system starts
     * the service again. What that rests on:
     *  - read here: [onStartCommand] returns `START_STICKY`, and the service is started (`startForegroundService` from
     *    `MainActivity` and `BootReceiver`) and never stopped by this app;
     *  - documented (`Service.START_STICKY`): "if this service's process is killed while it is started … leave it in
     *    the started state … Later the system will try to re-create the service";
     *  - read in AOSP main, not on his phone's build: a process that dies without a crash report reaches
     *    `ActivityManagerService.appDiedLocked` → `handleAppDiedLocked(…, allowRestart = true, …)` →
     *    `ActiveServices.killServicesLocked`, which schedules the restart of a started service that is not
     *    stop-if-killed (`scheduleServiceRestartLocked`; 1 s, ×4 when it ends again within 60 s). Android's own
     *    uncaught-error handler (`RuntimeInit`) first reports a crash (`handleApplicationCrash` →
     *    `AppErrors.handleAppCrashLocked`): the services' crash count rises (restarts stop at
     *    `BOUND_SERVICE_MAX_CRASH_RETRY`, 16 by the reviewer's memory, not read), and a second crash inside
     *    `MIN_CRASH_INTERVAL` (2 min) marks the process bad and restricts the app in App Standby (`FLAG_BUGGY`) —
     *    a foreground service is still restarted then (`tryAgain`, read). A stall at every start through that
     *    handler would stop being restarted after the limit; the two calls below are that handler's LAST two
     *    (`Process.killProcess(myPid)`, then `System.exit(10)`), without the report before them, and avoid all three;
     *  - measured on his phone (2026-11-04, `HANDOFF.md` §71; the next start's exit notes): two ends by `CRASH`
     *    25 s apart (10:25:03, 10:25:28, importance 125: the foreground service, no activity), and the service came
     *    back after each, going foreground from the background through the same `appDied` restart path a self-end
     *    takes. A self-end (`SIGNALED`) has not been seen on his phone yet: the next start's "an earlier process
     *    ended" note will show the first;
     *  - documented: a foreground service may start from the background when "the user turns off battery
     *    optimizations for your app", which this app asks for.
     * Nothing here touches the shell, the transport or the radio: the loop is stuck, and anything that waits on it
     * would keep the process up.
     */
    private fun endForRestart() {
        android.os.Process.killProcess(android.os.Process.myPid())
        kotlin.system.exitProcess(10)
    }

    /** [c1StepDown]: build C1-P R1 §1 — onCreate's first stack only (a rebuild in the same process passes false). */
    private fun startStack(target: Prefs.Target, c1StepDown: Boolean = false) {
        val prefs = Prefs(this)
        val dataDir = filesDir.toPath()
        // S1-1 P3: the working copy outlives the stack; its app lane follows the PC's address and credential
        workingCopy?.let { wc ->
            if (appLink != Triple(prefs.host, prefs.contentPort, prefs.token)) wc.reconnect(appClientFor(prefs, wc))
        }
        runningTarget = target
        if (target == Prefs.Target.GLASSES) acquireWakeLock()

        val t: Transport = if (target == Prefs.Target.GLASSES) {
            // The capability gate inside the transport refuses firmware without
            // the EVENCFW string, so even a mistaken switch against stock
            // glasses reads settings and refuses to paint.
            BleTransport(this, scope,
                remembered = { BleTransport.Remembered(prefs.leftAddress, prefs.leftName, prefs.rightAddress, prefs.rightName) },
                remember = { r -> prefs.rememberPair(r) },
                c1StageFile = dataDir.resolve(wm.damage.core.transport.CfwTransportBase.C1_STAGE_FILE),
                c1StageStepDown = c1StepDown,
                watch = LinkNotices.watch)
        } else {
            SimTransport(GlassFirmwareSim(), scope)
        }
        transport = t
        mirror = t.mirror

        // content scaling moved INTO the style transforms (Style.kt, 2026-08-31)
        val text = wm.damage.core.comp.CachedText(AndroidText(this))   // §40: the texture-cache recorder
        val persistence = Persistence(dataDir.resolve("state.json"))
        // loaded before anything reads or writes it; the shell's own load() at each session start keeps what it holds
        persistence.load()
        val sh = Shell(text, t, persistence, dataDir.resolve("journal.jsonl"), scope)
        sh.loopClock = AndroidLoopClock         // build W, package G (E4): the `slow` note's clocks
        sh.turns.clock = android.os.SystemClock::uptimeMillis   // RA-1: the watcher's clock; it stops in deep sleep
        sh.buildTag = "apk ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"
        shell = sh

        // §72: the shelf answers from its cache at once; a background refresh that finds a
        // changed listing asks the Reader to scan again (late-bound: the Reader takes `rc`)
        var onLibraryChanged: () -> Unit = {}
        // R-b H2: the link cell's tag is the health view's (the app lane's reach), as it stands when this stack starts
        sh.hostTag = phoneHealth?.view?.tag ?: wm.damage.core.shell.HostTag.NONE
        val rc = RemoteContent(
            prefs.host, prefs.contentPort, prefs.token, dataDir.resolve("bookcache"),
            onNotice = { detail -> sh.services.notifyInternal("content", detail) },
            onLibraryChanged = { onLibraryChanged() },
        )
        // Build S1-1 P4: Reader's core over the PC's books (RemoteContent: its cache and fetch unchanged), its state
        // read from the working copy (the PC's record, with this phone's waiting ops on top). Without a copy (it could
        // not start, said there), Reader runs on a record of its own in memory as before, from this store's local copy.
        val wc = workingCopy
        val reader = if (wc != null) {
            val core = wm.damage.core.windows.reader.ReaderCore(rc, scope)
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            readerSource = src
            wm.damage.core.windows.reader.ReaderGlasses(text, core, src, scope, AndroidImages(),
                device = wc.device, buildsLine = { wc.client?.contractState?.line(core.window) })
        } else {
            ReaderWindow(text, rc, scope, AndroidImages())
        }
        readerGlasses = reader
        onLibraryChanged = { reader.libraryChanged() }
        // S1-2 Q3: this stack's shell is the notice mirror's sink while it runs (held while no session runs)
        noticeMirror?.let { m ->
            sh.noticeInput = m
            m.attach(sh.noticeSink)
        }
        deckFetch?.let { f ->                       // POP P6b: a deck's card, fetched at its notice's arrival
            sh.deckFetch = f
            f.attach(sh.deckSink)
        }
        // S1-5 S: Settings' values are the PC record's, read and written through the working copy (this phone's waiting
        // ops on top; the local copy shows until the copy has heard Settings). Without a copy the shell keeps them in its
        // own store, as before.
        if (wc != null) {
            val src = wm.damage.core.app.LocalWindowSource(wm.damage.core.shell.SettingsCore(), wc)
            settingsSource = src
            sh.settingsSource = src
        }
        sh.register(reader)
        // Tmux (TMUX.md): the provider lives on the content host — same
        // host/port/token as the library, so the sessions just appear (§3.1)
        val tp = RemoteTmuxProvider(prefs.host, prefs.contentPort, prefs.token, scope)
        tmuxProvider = tp
        // Build S1-3 B16: Tmux's rows and mutes read from the working copy (the PC record's); the sessions, frames and
        // keys through the provider at today's pace; its alerts raised by the PC into the notice record (the mirror).
        // Without a copy, Tmux runs on a record of its own.
        val tmuxWin = if (wc != null) {
            val core = wm.damage.core.windows.tmux.TmuxCore()
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            tmuxSource = src
            wm.damage.core.windows.tmux.TmuxGlasses(text, tp, scope, core, src)
        } else TmuxWindow(text, tp, scope)
        tmuxGlasses = tmuxWin
        sh.register(tmuxWin)
        // Files (2026-09-01, the first §16.10 window-channel consumer): the
        // PC's filesystem browsed from the phone; theme icons fetched and
        // cached the same way. App-alone the window is honestly unavailable
        // (a filesystem does not cache) — the staleness line says so.
        var filesOnChannel: wm.damage.core.windows.files.FilesGlasses? = null
        val fp = wm.damage.core.windows.files.RemoteFilesProvider(
            prefs.host, prefs.contentPort, prefs.token, scope,
            onState = { s -> if (s.isEmpty()) filesOnChannel?.channelUp() },   // FILES (11-20): a failed listing again
            cacheDir = dataDir.resolve("wincache/files"))          // §47: the last answers, at once
        filesProvider = fp
        // S1-2 Q5: Files' records (the clipboard, sort, hidden, Size) read from the working copy, the filesystem calls
        // as today through the PC's window channel (the PC's one job slot). Without a copy, as before.
        val files = if (wc != null) {
            val core = wm.damage.core.windows.files.FilesCore()
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            filesSource = src
            wm.damage.core.windows.files.FilesGlasses(text, core, src, fp, scope, AndroidImages(), device = wc.device)
        } else wm.damage.core.windows.files.FilesWindow(text, fp, scope, AndroidImages())
        filesGlasses = files
        filesOnChannel = files
        sh.register(files)
        // Torrents (2026-09-01, TORRENTS.md): qBittorrent + TorrentLeech live on
        // the PC; the phone polls the host through the window channel at its
        // own pacing (2 s focused / 15 s idle) and shows the host's own
        // staleness when qBittorrent is down. App-alone: honestly unavailable.
        val torp = wm.damage.core.windows.torrents.RemoteTorrentsProvider(
            prefs.host, prefs.contentPort, prefs.token, scope,
            cacheDir = dataDir.resolve("wincache/torrents"))       // §47: the last snapshot, at once
        torrentsProvider = torp
        // Build S1-2 Q4: Torrents' core over the working copy (its search recents, Notify rows and Size are the PC
        // record's); the transfer table, the tracker and the program ops stay this provider's at today's paces (A.3,
        // A.4). While the PC shares both `torrents` and `notices` it raises Torrents' notices into its record and this
        // phone shows them from it (the mirror); otherwise this presenter raises them from its provider as today
        // (C§9.7 item 2). Without a copy, Torrents runs on a record of its own.
        val torWin = if (wc != null) {
            val core = wm.damage.core.windows.torrents.TorrentsCore()
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            torrentsSource = src
            wm.damage.core.windows.torrents.TorrentsGlasses(text, torp, scope, core, src,
                recordNotices = { wc.shares(core.window) && wc.shares(wm.damage.core.app.Notices.WINDOW) },
                device = wc.device, buildsLine = { wc.client?.contractState?.line(core.window) })
        } else {
            wm.damage.core.windows.torrents.TorrentsWindow(text, torp, scope)
        }
        torrentsGlasses = torWin
        sh.register(torWin)
        // Music (2026-09-02, MUSIC.md; S1-4 K): the library and the PLAYER live with the service (`startMusicPlayer`);
        // this stack's presenter reads Music's record from the copy (the player's source) and drives that player
        val ml = musicLibrary
        val mplayer = musicPlayer
        if (ml != null && mplayer != null) {
            val msrc = musicSource
            val mw = if (msrc != null) wm.damage.core.windows.music.MusicGlasses(text, ml, mplayer, scope,
                msrc.core as wm.damage.core.windows.music.MusicCore, msrc)
            else wm.damage.core.windows.music.MusicWindow(text, ml, mplayer, scope)
            musicGlasses = mw
            sh.register(mw)
        }
        // Games is pure Kotlin — no provider, no channel, no `needs`. S1-5 G: its world is the PC record's, read from the
        // working copy; the phone is its engine host and writes it at the settle points. Without a copy, Games runs on a
        // record of its own in memory.
        val gamesWin = if (wc != null) {
            val core = wm.damage.core.windows.games.GamesCore()
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            gamesSource = src
            wm.damage.core.windows.games.GamesGlasses(text, scope, core, src)
        } else wm.damage.core.windows.games.GamesWindow(text, scope)
        gamesGlasses = gamesWin
        sh.register(gamesWin)
        // Feed (FEED.md §3.6): the PC's engine over the window channel. Build S1-3 B5 (C§14 (a) row 1, his ruling of
        // 11-12): the phone's own fetching is retired — with the PC out of reach Feed shows what it last had under the
        // channel's staleness line. The old engine's folder stays on disk (deleting it is his), its size said once.
        val feedRemote = wm.damage.core.windows.feed.RemoteFeedProvider(prefs.host, prefs.contentPort, prefs.token, scope)
        feedProvider = feedRemote
        oldFeedFolder(dataDir.resolve("feed"))
        // B16: Feed's core over the working copy (read marks, flags, places and rows are the PC record's; the PC raises
        // its notices). Without a copy, Feed runs on a record of its own.
        val feedWin = if (wc != null) {
            val core = wm.damage.core.windows.feed.FeedCore()
            val src = wm.damage.core.app.LocalWindowSource(core, wc)
            feedSource = src
            wm.damage.core.windows.feed.FeedGlasses(text, feedRemote, scope, core, src, device = wc.device)
        } else wm.damage.core.windows.feed.FeedWindow(text, feedRemote, scope)
        feedGlasses = feedWin
        sh.register(feedWin)
        val ri = RemoteIcons(prefs.host, prefs.contentPort, prefs.token,
            dataDir.resolve("icons"), scope, onLoaded = { sh.requestRepaint() })
        remoteIcons = ri
        sh.iconSource = ri
        // Build W, package D (R6 P12; the spec's D2): the bus watcher's phone side. The PC reads the hub and keeps
        // the alerts; this copy hands every change to delivery — the glasses through the shell's host entry, the
        // phone's shade through [busAlerts] (its own channels, never `onUrgent` and never Global `Phone
        // notifications`) — and "home unreachable" weighs the channel's last frame against the phone's own network.
        val delivery = AlertDelivery(sh, busAlerts, phoneOn = { prefs.phoneAlerts })
        // Build W, package F (W-decisions G): the phone's own position says home or away; it learns where the bus is
        // while the PC sees its link on the bus network. OFF until precise location is allowed all the time; the
        // position stays on the phone (a file in the no-backup directory, which Auto Backup never copies) and only
        // the word and the fix's age go to the PC, on the table asks below.
        val place = PlaceWatch(AndroidPlaceSource(this), FilePlaceStore(noBackupFilesDir.toPath().resolve(PLACE_FILE)),
            enabled = { prefs.presenceLocation }, say = { line -> sh.journalNote("place", line) })
        placeWatch = place
        placeJob = place.start(scope)
        val rb = RemoteBastion(prefs.host, prefs.contentPort, prefs.token, scope, dataDir.resolve("wincache/bastion"), delivery,
            place = place)
        remoteBastion = rb
        // POP P3b (D54 item 2): a bus alert's box on the glasses carries Acknowledge; its tap goes through the same
        // `ack {id, episode}` as the notification's button (one door: RemoteBastion.ack), off the loop on this scope
        sh.noticeActions = AlertAckDoor(rb::ack, scope)
        val net = NetState(this)
        netState = net
        homeWatchJob = HomeWatch({ rb.lastHeardMs() }, net, { prefs.homeUnreachableMin }, delivery).start(scope)
        // verdict 21: urgent internal notices reach the phone ONLY when the
        // Global "Phone notifications" switch is on; the shell's own box
        // already shows them on glass
        sh.onUrgent = { source, body -> if (sh.settings.phoneNotifications) urgentNotification(source, body) }
        // 0.64 (`HANDOFF.md` §75.4 calls 1-3, `DESIGN.md` §9.3): low glasses battery, once per discharge, on a
        // channel of its own — beside `onUrgent` and NOT through it: `Phone notifications` does not gate
        // this one (Android's own settings for the "Glasses battery" channel do). Withdrawn when the
        // shell's latch opens again (a charging reading, or 25 % and more). Called on the shell's loop
        // or, with no session running, on its event collector — `NotificationManager` is safe on either.
        // A new shell's latch starts open, so nothing on the phone is its: a notification left by the
        // stack before this one (a target switch, a process that ended while it was showing) has no
        // latch that could ever withdraw it. This shell says it again at its first low reading.
        channels().cancel(BATTERY_NOTIF_ID)
        sh.onGlassesBattery = { low, pct ->
            // R2 (RG-3): the answer is whether the phone showed it; a withdrawal's answer is not read
            if (low) batteryNotification(pct, simulated = target != Prefs.Target.GLASSES)
            else { channels().cancel(BATTERY_NOTIF_ID); true }
        }
        sh.hostSettings = listOf(
            HostSetting("Target", listOf("sim", "glasses"),
                current = { if (prefs.target == Prefs.Target.GLASSES) "glasses" else "sim" },
                apply = { v -> switchTarget(if (v == "glasses") Prefs.Target.GLASSES else Prefs.Target.SIM) }),
        )
        // Build W (the spec's §2(d), the lead's decision B.3): the Settings category "Bastion", built ONCE per stack —
        // Settings matches a staged row by identity. `Phone · alerts` and `Home unreachable` are the phone's own rows,
        // kept in [Prefs] only (never in ShellSettings); the shared rows are BastionRows'. Acknowledge is on the alert's
        // box (POP P3b) and on its notification, not a row.
        sh.hostCategories = listOf(BastionRows.category(sh, listOf(
            HostSetting("Phone · alerts", listOf("on", "off"),
                current = { if (prefs.phoneAlerts) "on" else "off" },
                // fix round 1: the change reconciles the shade at once (off withdraws, on posts what is raised silently)
                apply = { v -> prefs.setPhoneAlerts(v == "on"); delivery.phoneRowChanged(v == "on", rb.raised()) }),
            HostSetting("Home unreachable", Prefs.HOME_UNREACHABLE_OPTIONS,
                current = { Prefs.homeUnreachableLabel(prefs.homeUnreachableMin) },
                apply = { v -> prefs.setHomeUnreachableMin(Prefs.homeUnreachableMinutes(v)) }),
            // package F (G.5): display-only — the phone's own reading ("location: not allowed …", "location: home (fix
            // 3 min old)"); never a coordinate or a distance (G.6). Named `Position`, not `Presence`: Global already
            // has a `Presence` row (the rows at rest), which this is not
            HostSetting("Position", { listOf(place.stateLine()) }, { place.stateLine() },
                { /* display-only: a tap keeps nothing */ }),
            HostSetting("Presence · location", listOf("off", "on"),
                current = { if (prefs.presenceLocation) "on" else "off" },
                // the change takes effect at once, off the loop (the tick may start or stop the platform's updates)
                apply = { v -> prefs.setPresenceLocation(v == "on"); scope.launch(Dispatchers.IO) { place.tick() } }),
        ), rb))

        val name = target.name.lowercase()
        val k = ShellKeeper(sh, t, scope,
            onStatus = { s ->
                statusLine = "$s · $name"
                updateNotification(statusLine)
            },
            onTerminal = { reason -> onTerminal(target, reason) })
        keeper = k
        stackGeneration++
        // RA-1: a turn of this shell's loop open past LoopWatch.STUCK_MS of running time is recorded (the uncaught-
        // error record: the next start raises it as a `process` fault and steps the C1 ladder down) and ends the process
        loopWatch = wm.damage.core.shell.LoopWatch(sh.turns, UncaughtRecord::recordOnly, { endForRestart() }).also { it.start() }
        k.start()

        // the notification follows the transport's detail line
        scope.launch {
            var shown = ""
            while (isActive) {
                delay(2_000)
                val s = displayStatus()
                if (s != shown) { shown = s; updateNotification(s) }
            }
        }

        // battery into the top bar's P cell
        scope.launch {
            val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
            while (isActive) {
                val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (pct in 1..100) sh.phoneBattery = Chrome.Battery(pct)
                delay(60_000)
            }
        }

        // Build W (the lead's decision B.4; the spec's D6): ONE reach gate for the phone's two listeners — a connection
        // that did not arrive on loopback or the tailnet is closed unread, and said (paced) in the log and the journal
        val reach = ReachGate(Side.PHONE, sink = { line -> Log.w("reach", line); sh.journalNote("reach", line) })

        // the browser replica: the same mirror, from any browser on the tailnet
        try {
            val rs = ReplicaServer(prefs.replicaPort, prefs.token, { mirror }, { replicaStatus() },
                onInput = { postGesture(it) }, onText = { postText(it) },
                // 0.64: a probe is offered to the SHELL first (`rest=on|off` is its own, `Shell.devProbe`),
                // then to the transport
                onProbe = { n, v ->
                    if (shell?.devProbe(n, v) != true)
                        transport?.devProbe(n, v) ?: Log.w("service", "probe $n=$v with no transport")
                },
                journalPath = { filesDir.toPath().resolve("journal.jsonl") },
                logDir = { filesDir.toPath().resolve(LOG_DIR) }, reach = reach)
            rs.start()
            replica = rs
        } catch (e: Exception) {
            Log.e("replica", "browser replica failed to start", e)   // the sink raises the notice
        }

        // the transport seam server: answers the PC's standby probe (§19.2 —
        // "does the APK want the radio?"), and still accepts an EXPLICIT
        // remote claim (`--transport remote`, the deliberate dev override)
        if (prefs.seamServer) {
            try {
                val server = RemoteTransportServer(t, prefs.transportPort, prefs.token, scope,
                    onRemoteDriver = { driving -> onRemoteDriver(driving) },
                    statusFor = {
                        wm.damage.core.transport.SeamStatus(
                            wantsRadio = Prefs(this).target == Prefs.Target.GLASSES && !destroyed,
                            driving = transport?.state?.value?.started == true,
                            line = displayStatus())
                    },
                    reach = reach)
                server.start()
                seamServer = server
            } catch (e: Exception) {
                Log.e("seam", "transport server failed to start", e)   // the sink raises the notice
            }
        }
    }

    /** True once onDestroy has run — a mid-flight rebuild must not resurrect
     *  the stack on a destroyed service. */
    @Volatile private var destroyed = false
    private val rebuilding = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Tear the whole stack down in order — server first (no new claims), then
     *  the keeper (stops the shell, saves state), then the scope. Synchronized:
     *  the shutdown thread, a rebuild and a takeover claim can all reach for
     *  the stack at once. */
    /** The status line the browser replica shows. */
    private fun replicaStatus(): ReplicaServer.Status {
        val st = transport?.state?.value
        return ReplicaServer.Status(
            transport = st?.transportName ?: "none",
            connected = st?.connected ?: false, started = st?.started ?: false, leaseHeld = st?.leaseHeld ?: false,
            ackMs = st?.ackMsEma?.toInt() ?: 0, bytesPerSec = st?.bytesPerSecEma?.toInt() ?: 0,
            driver = if (remoteDriving) "PC shell over the seam" else "phone shell",
            note = shell?.lastDivergence?.let { "DIVERGE: $it" } ?: displayStatus(),
        )
    }

    @Synchronized
    private fun stopStack() {
        // the keeper and shell are taken out FIRST: a seam session ending
        // under the server's close must not resume a keeper being stopped
        val k = keeper
        keeper = null
        shell?.let { s -> noticeMirror?.detach(s.noticeSink) }   // S1-2 Q3: the mirror outlives the stack
        shell?.let { s -> deckFetch?.detach(s.deckSink) }        // POP P6b: so does the deck fetch
        shell?.settingsSource = null                              // S1-5 S: the shell leaves Settings' source
        shell = null
        replica?.close()
        replica = null
        seamServer?.close()
        seamServer = null
        if (k != null) {
            try {
                runBlocking { k.stop() }
            } catch (e: Exception) {
                Log.e("service", "keeper stop failed", e)
            }
        }
        // RA-1: only now — a stop that waits on a stuck loop is still watched until it returns
        loopWatch?.close()
        loopWatch = null
        // THIS host owns the radio session ("the session outlives the
        // driver", 2026-08-31): remote drivers only ever release their claim,
        // and a PAUSED shell's stop() skips the transport — so the stack
        // teardown stops it explicitly, exactly once, here. Idempotent when
        // the keeper's stop already did it.
        try {
            transport?.let { runBlocking { it.stop() } }
        } catch (e: Exception) {
            Log.w("service", "transport stop at stack teardown: ${e.message}")
        }
        try { tmuxProvider?.close() } catch (e: Exception) { Log.w("service", "tmux provider close: ${e.message}") }
        tmuxProvider = null
        // S1-3 B16: Tmux's presenter leaves its source, and the source the working copy, as Reader's
        try { tmuxGlasses?.detach() } catch (e: Exception) { Log.w("service", "tmux detach: ${e.message}") }
        tmuxGlasses = null
        try { tmuxSource?.close() } catch (e: Exception) { Log.w("service", "tmux source close: ${e.message}") }
        tmuxSource = null
        // S1-1 P4: the presenter leaves the source, and the source the working copy (which outlives the stack)
        try { readerGlasses?.detach() } catch (e: Exception) { Log.w("service", "reader detach: ${e.message}") }
        readerGlasses = null
        try { readerSource?.close() } catch (e: Exception) { Log.w("service", "reader source close: ${e.message}") }
        readerSource = null
        // S1-2 Q5: Files' presenter leaves its source, and the source the working copy, as Reader's
        try { filesGlasses?.detach() } catch (e: Exception) { Log.w("service", "files detach: ${e.message}") }
        filesGlasses = null
        try { filesSource?.close() } catch (e: Exception) { Log.w("service", "files source close: ${e.message}") }
        filesSource = null
        try { filesProvider?.close() } catch (e: Exception) { Log.w("service", "files provider close: ${e.message}") }
        // S1-2 Q4: the presenter leaves its provider and the source, and the source the working copy
        try { torrentsGlasses?.detach() } catch (e: Exception) { Log.w("service", "torrents detach: ${e.message}") }
        torrentsGlasses = null
        try { torrentsSource?.close() } catch (e: Exception) { Log.w("service", "torrents source close: ${e.message}") }
        torrentsSource = null
        try { torrentsProvider?.close() } catch (e: Exception) { Log.w("service", "torrents provider close: ${e.message}") }
        // S1-3 B16: the presenter leaves its provider and the source, and the source the working copy
        try { feedGlasses?.detach() } catch (e: Exception) { Log.w("service", "feed detach: ${e.message}") }
        feedGlasses = null
        try { feedSource?.close() } catch (e: Exception) { Log.w("service", "feed source close: ${e.message}") }
        feedSource = null
        try { feedProvider?.close() } catch (e: Exception) { Log.w("service", "feed provider close: ${e.message}") }
        // S1-5 G: the presenter leaves the source, and the source the working copy
        try { gamesGlasses?.detach() } catch (e: Exception) { Log.w("service", "games detach: ${e.message}") }
        gamesGlasses = null
        try { gamesSource?.close() } catch (e: Exception) { Log.w("service", "games source close: ${e.message}") }
        gamesSource = null
        // S1-5 S: Settings' source leaves the working copy (the shell left it above)
        try { settingsSource?.close() } catch (e: Exception) { Log.w("service", "settings source close: ${e.message}") }
        settingsSource = null
        feedProvider = null
        torrentsProvider = null
        // S1-4 K (ruling 9): the presenter leaves; the player and library outlive the stack (closed at the service's end)
        try { musicGlasses?.detach() } catch (e: Exception) { Log.w("service", "music detach: ${e.message}") }
        musicGlasses = null
        filesProvider = null
        try { remoteIcons?.close() } catch (e: Exception) { Log.w("service", "icons close: ${e.message}") }
        remoteIcons = null
        // build W: taken out first, so an Acknowledge tap from here on answers "Damage is restarting"
        val rb = remoteBastion
        remoteBastion = null
        try { rb?.close() } catch (e: Exception) { Log.w("service", "bastion close: ${e.message}") }
        homeWatchJob?.cancel()
        homeWatchJob = null
        try { netState?.close() } catch (e: Exception) { Log.w("service", "network state close: ${e.message}") }
        netState = null
        // package F: the position updates are removed with the stack (PlaceWatch.close → AndroidPlaceSource.stop)
        placeJob?.cancel()
        placeJob = null
        try { placeWatch?.close() } catch (e: Exception) { Log.w("service", "place close: ${e.message}") }
        placeWatch = null
        scope.cancel()
        transport = null
        mirror = null
        releaseWakeLock()
    }

    /**
     * Build S1-1, P3: the core executor, the working copy (loaded on the executor, off the main thread: `copy.json`,
     * `queue.jsonl` under `workcopy/`) and its app lane, once per service. A failure here is said (the sink raises the
     * notice) and the stack starts all the same: no window reads the copy yet.
     */
    /** S1-3 B5: the retired engine's folder, said once per process with its size (deleting it is his). */
    private var oldFeedSaid = false

    private fun oldFeedFolder(dir: java.nio.file.Path) {
        if (oldFeedSaid || !java.nio.file.Files.isDirectory(dir)) return
        oldFeedSaid = true
        try {
            val bytes = java.nio.file.Files.walk(dir).use { w -> w.filter { java.nio.file.Files.isRegularFile(it) }.mapToLong { java.nio.file.Files.size(it) }.sum() }
            Log.i("service", "the phone's old Feed engine folder $dir holds ${bytes / 1024} KiB; nothing reads it now (it is his to delete)")
        } catch (e: Exception) {
            Log.w("service", "the old Feed engine folder $dir could not be measured: ${e.message}")
        }
    }

    private fun startWorkingCopy(dir: java.nio.file.Path, journalFile: java.nio.file.Path) {
        try {
            val ex = CoreExecutor()
            coreExecutor = ex
            val wc = WorkingCopy(dir.resolve("workcopy"), AppHost.WINDOWS, ex,
                note = { line -> Journal.appendNote(journalFile, "workcopy", line) })
            workingCopy = wc
            // R-b H2: the phone's health lines and the link cell's tag, for the service's life; on the lane before it
            // connects, so the first welcome already asks for the PC's record of them
            val ph = PhoneHealth(wc, ::glassesNow, "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})", serviceScope,
                onView = { v -> shell?.hostTag = v.tag })
            wc.laneWatchers += ph
            phoneHealth = ph
            ph.start()
            wc.start(appClientFor(Prefs(this), wc))
            // S1-2 Q3: the PC's notices on this phone's glasses; nothing is adopted or popped until the PC shares
            // the window, and the cursor is kept beside the copy
            noticeMirror = wm.damage.core.app.NoticeMirror(wc, shared = { wc.shares(wm.damage.core.app.Notices.WINDOW) },
                cursorFile = dir.resolve("workcopy").resolve(wm.damage.core.app.NoticeMirror.CURSOR_FILE),
                say = { line -> Journal.appendNote(journalFile, "notices", line) })
            deckFetch = wm.damage.core.app.DeckFetch.overCopy(wc)
        } catch (e: Exception) {
            Log.e("workcopy", "the working copy could not be started (${e::class.simpleName}: ${e.message}); " +
                "the stack starts without it", e)
        }
    }

    /**
     * S1-4 K (ruling 9; the lean spec's §3.4): the music library on the window channel and the phone's player, once per
     * service, on the working copy as host `phone`: off the playing host its verbs go to the PC (`request("player")`),
     * and the PC's relayed verbs come back to it (`cmd`). Nothing here plays: a restore stages, never starts.
     */
    private fun startMusicPlayer(dir: java.nio.file.Path, journalFile: java.nio.file.Path) {
        try {
            val prefs = Prefs(this)
            val ml = wm.damage.core.windows.music.RemoteMusicLibrary(prefs.host, prefs.contentPort, prefs.token, prefs.mediaPort,
                dir.resolve("music"), serviceScope, onState = { line -> musicPlayer?.onPcLinkLine(line) })
            musicLibrary = ml
            val player = wm.damage.phone.music.AndroidMusicPlayer(this, ml, serviceScope, onEngaged = { promoteToMediaPlayback() })
            player.journal = { line -> Journal.appendNote(journalFile, "music", line) }      // M6: the player's decisions
            musicPlayer = player
            val wc = workingCopy ?: return
            val src = wm.damage.core.app.LocalWindowSource(wm.damage.core.windows.music.MusicCore(), wc)
            musicSource = src
            player.bind(src, wm.damage.core.windows.music.MusicCore.PHONE) { verb, args, done -> ml.player(verb, args, done) }
            ml.onCmd = { verb, args, done -> player.command(verb, args, done) }
            player.prepareSession()
        } catch (e: Exception) {
            Log.e("music", "the music player could not be started (${e::class.simpleName}: ${e.message})", e)
        }
    }

    /** S1-4 K: at the service's end, after the last stack and before the copy closes. */
    private fun closeMusicPlayer() {
        try { musicSource?.close() } catch (e: Exception) { Log.w("service", "music source close: ${e.message}") }
        musicSource = null
        try { musicPlayer?.close() } catch (e: Exception) { Log.w("service", "music player close: ${e.message}") }
        musicPlayer = null
        try { musicLibrary?.close() } catch (e: Exception) { Log.w("service", "music library close: ${e.message}") }
        musicLibrary = null
    }

    /** The app lane to the PC [prefs] names, on the service's scope; the address it names is kept in [appLink]. */
    private fun appClientFor(prefs: Prefs, wc: WorkingCopy): (String) -> AppClient {
        val link = Triple(prefs.host, prefs.contentPort, prefs.token)
        appLink = link
        return { stream -> AppClient(link.first, link.second, AppClient.Credential.Token(link.third), stream, wc, serviceScope) }
    }

    /** R-b H2: one snapshot of the running stack's glasses side for [PhoneHealth] (volatile fields only). */
    private fun glassesNow(): PhoneHealth.Glasses {
        val sh = shell
        return PhoneHealth.Glasses(sh?.statusLine, runningTarget != Prefs.Target.GLASSES, sh?.glassesBatteryPct,
            (transport as? wm.damage.core.transport.CfwTransportBase)?.ladder)
    }

    /** At the service's end, after the last stack: the lane ends, the copy saves what it has not and its writers
     *  finish what they were handed, then the executor and the service's scope end. */
    private fun closeWorkingCopy() {
        val wc = workingCopy
        workingCopy = null
        phoneHealth?.close()
        phoneHealth = null
        wc?.laneWatchers?.clear()
        try { noticeMirror?.close() } catch (e: Exception) { Log.w("workcopy", "notice mirror close: ${e.message}") }
        noticeMirror = null
        deckFetch?.close()
        deckFetch = null
        try {
            wc?.close()
        } catch (e: Exception) {
            Log.e("workcopy", "the working copy did not close cleanly", e)
        }
        coreExecutor?.shutdown()
        coreExecutor = null
        serviceScope.cancel()
    }

    /** Rebuild the stack on [target] on a worker thread, one rebuild at a time. */
    /** A switch requested while a rebuild runs: applied when it finishes. */
    private val queuedTarget = java.util.concurrent.atomic.AtomicReference<Prefs.Target?>(null)

    private fun rebuild(target: Prefs.Target, why: String) {
        if (destroyed) return
        if (!rebuilding.compareAndSet(false, true)) {
            queuedTarget.set(target)
            Log.w("service", "rebuild already in progress — $why queued behind it")
            statusLine = "rebuilding… ($why queued)"
            updateNotification(statusLine)
            // the runner may have finished between our CAS and our set: drain
            // it ourselves in that case, so a queued switch is never lost
            if (!rebuilding.get()) queuedTarget.getAndSet(null)?.let { q -> if (!isRunning(q)) rebuild(q, why) }
            return
        }
        statusLine = "rebuilding ($why)"
        updateNotification(statusLine)
        Thread({
            synchronized(this@ShellService) {
                try {
                    stopStack()
                    if (!destroyed) {
                        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
                        startStack(target)
                    }
                } catch (e: Exception) {
                    statusLine = "REBUILD FAILED: ${e.message ?: e::class.simpleName}"
                    Log.e("service", statusLine)   // the sink raises the notice
                    updateNotification(statusLine)
                    // startStack acquires the wake lock FIRST — a failed build
                    // must not hold CPU forever while driving nothing (R3#4);
                    // the next rebuild trigger (a switch, BT, boot) re-acquires
                    releaseWakeLock()
                } finally {
                    rebuilding.set(false)
                }
            }
            // a switch that arrived meanwhile — for a target that is not up
            // now (a failed build counts as not up) — is applied, not dropped
            queuedTarget.getAndSet(null)?.let { q -> if (!isRunning(q)) rebuild(q, "queued switch") }
        }, "damage-stack-rebuild").start()
    }

    /** Is [target] the stack that is up now? A failed build leaves no keeper
     *  and a refused transport leaves a terminal one: neither counts, so a
     *  switch to that target rebuilds it (round 3 b3-2, round 4 R4-5). */
    private fun isRunning(target: Prefs.Target): Boolean {
        val k = keeper
        return target == runningTarget && k != null && k.state != ShellKeeper.State.TERMINAL
    }

    /** The display target changed (strip button or Settings row): persist and
     *  rebuild. Called on the shell loop or the UI thread — never blocks. */
    fun switchTarget(target: Prefs.Target) {
        Prefs(this).setTargetGlasses(target == Prefs.Target.GLASSES)
        if (isRunning(target)) {
            Log.i("service", "target ${target.name} already running")
            return
        }
        rebuild(target, "target → ${target.name.lowercase()}")
    }

    /** The keeper gave up on this transport: for GLASSES that means the
     *  firmware refused the display (not the CFW). Fall back to the simulator
     *  so the phone screen keeps working, and say so persistently. */
    private fun onTerminal(target: Prefs.Target, reason: String) {
        statusLine = "${target.name.lowercase()} refused: $reason"
        updateNotification(statusLine)
        if (target == Prefs.Target.GLASSES) {
            urgentNotification("glasses",
                "The glasses refused the display: $reason. Showing the simulator instead; " +
                    "the Target setting still says glasses — restart the app after the firmware is right.")
            rebuild(Prefs.Target.SIM, "fallback after refusal")
        } else {
            urgentNotification("shell", "the simulator target ended: $reason")
        }
    }

    /**
     * A remote (PC) shell claimed or released our transport. Called on the seam
     * server's session thread and deliberately BLOCKING on the claim: the
     * server does not process the remote's "start" until the local shell has
     * fully stopped, so the two drivers can never overlap on the transport.
     */
    private fun onRemoteDriver(driving: Boolean) {
        remoteDriving = driving
        val k = keeper
        if (driving) {
            Log.i("service", "PC shell claimed the transport — local shell yielding")
            if (k != null) {
                try {
                    runBlocking { k.pause("PC shell driving") }
                } catch (e: Exception) {
                    Log.e("service", "local shell pause on takeover failed", e)
                }
            }
            statusLine = "PC shell driving"
            updateNotification(statusLine)
        } else {
            if (destroyed) return
            Log.i("service", "PC shell gone — local shell resuming")
            statusLine = "local shell resuming"
            updateNotification(statusLine)
            k?.resume()
        }
    }

    /** A gesture from the phone screen enters through the transport so it
     *  reaches whichever shell drives (the PC's during a takeover). */
    fun postGesture(type: Int) {
        transport?.injectInput(type) ?: Log.w("service", "gesture $type with no transport")
    }

    /** A typed line from the strip or the browser page — same routing rule as
     *  gestures: through the transport, to whichever shell drives. */
    fun postText(line: String) {
        transport?.injectText(line) ?: Log.w("service", "typed line with no transport")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_ACK) onAcknowledgeTap(intent)
        return START_STICKY
    }

    /**
     * Build W (the lead's decision B.3; the spec's D4): a bus alert notification's Acknowledge button. Acknowledge is an
     * action on the alert — the channel's `ack {id, episode}` — sent on the running stack's scope off the main thread;
     * the notification then says the answer. The PC's `acked` event updates it again through the push. Out of reach
     * nothing is queued and nothing is retried: the button stays, so a later tap can try again.
     */
    private fun onAcknowledgeTap(intent: Intent) {
        val id = intent.getStringExtra(EXTRA_ALERT_ID)
        val episode = intent.getLongExtra(EXTRA_EPISODE, -1L)
        if (id == null || episode < 0) {
            Log.e("bastion", "an Acknowledge tap that names no alert (id $id, episode $episode) — nothing sent")
            return
        }
        val rb = remoteBastion
        if (rb == null) {
            Log.w("bastion", "Acknowledge $id episode $episode: no stack is running — not sent")
            ackAnswer(id, episode, "not acknowledged — Damage is restarting", keepButton = true)
            return
        }
        scope.launch(Dispatchers.IO) {
            val (text, done) = try {
                val a = rb.ack(id, episode)
                if (a.ok) "acknowledged" to true else "not acknowledged — ${a.reason ?: "the alert is ${a.state.wire}"}" to true
            } catch (e: Exception) {
                Log.w("bastion", "Acknowledge $id episode $episode did not reach home: ${e.message}")
                "not acknowledged — home not answering" to false
            }
            Log.i("bastion", "Acknowledge (the phone's notification) $id episode $episode: $text")
            ackAnswer(id, episode, text, keepButton = !done)
        }
    }

    override fun onDestroy() {
        // NEVER block the main thread on transport teardown (ANR): state saves
        // continuously (2 s debounce), so the async stop loses at most the last
        // moments — an ANR would lose the process mid-write instead.
        destroyed = true
        val sink = logSink
        logSink = null
        Thread({
            // the sink stays for the stop itself: a failure in the final save or
            // the disconnect must still reach the person (round 3, b3-1)
            try { stopStack() } catch (e: Exception) { Log.e("service", "shutdown failed", e) }
            finally {
                closeMusicPlayer()
                closeWorkingCopy()
                sink?.let { Log.removeSink(it) }
            }
        }, "damage-shutdown").start()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ notices
    private fun channels(): NotificationManager {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, "Damage", NotificationManager.IMPORTANCE_LOW),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_URGENT, "Damage errors", NotificationManager.IMPORTANCE_HIGH),
        )
        // 0.64: the glasses' low battery. DEFAULT importance (the lead's ruling on the P4 review's
        // finding 18): one sound, no heads-up over whatever the phone is showing; the channel's own
        // page in Android's settings is where that is changed.
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BATTERY, "Glasses battery", NotificationManager.IMPORTANCE_DEFAULT),
        )
        // Build W (the lead's decision A.4): the bus watcher's three channels, beside "Glasses battery" and, like it,
        // never behind Global `Phone notifications` — the phone-owned `Phone · alerts` row and Android's own page for
        // each channel are what turn them off. An urgent alert is the one at HIGH (heads-up).
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BUS, "Bus alerts", NotificationManager.IMPORTANCE_DEFAULT),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BUS_URGENT, "Bus alerts · urgent", NotificationManager.IMPORTANCE_HIGH),
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_HOME, "Home unreachable", NotificationManager.IMPORTANCE_DEFAULT),
        )
        return nm
    }

    /**
     * The phone's shade as the bus watcher's delivery uses it (`PhoneAlerts`, build W). One notification per alert,
     * tagged `bastion:<id>` under one id, so [PhoneAlerts.shownIds] reads the shade itself; one fixed notification for
     * "home unreachable". Called from the watcher's coroutines on any thread; `NotificationManager` is safe on each.
     */
    private val busAlerts = object : PhoneAlerts {
        override fun show(rec: AlertRecord, kind: AlertDelivery.Kind, body: String, silent: Boolean) =
            busNotification(rec, body, silent)

        override fun cancel(id: String) = synchronized(busLock) { channels().cancel(BUS_TAG + id, BUS_NOTIF_ID) }

        override fun shownIds(): Set<String> =
            channels().activeNotifications.filter { it.id == BUS_NOTIF_ID && it.tag?.startsWith(BUS_TAG) == true }
                .map { it.tag.removePrefix(BUS_TAG) }.toSet()

        override fun homeShow(text: String, silent: Boolean) = homeNotification(text, silent)

        override fun homeCancel() = channels().cancel(HOME_NOTIF_ID)
    }

    /** One posting and one answer at a time on a bus notification: [ackAnswer] reads the shown one and re-posts it. */
    private val busLock = Any()

    /** The phone will not show a notification on [channel]: the app's notifications are off, or that channel is.
     *  `notify()` then does nothing, with no error — so it is said in the log. */
    private fun shadeOff(nm: NotificationManager, channel: String): Boolean =
        nm.getNotificationChannel(channel)?.importance == NotificationManager.IMPORTANCE_NONE ||
            !NotificationManagerCompat.from(this).areNotificationsEnabled()

    /** A bus alert's notification: on "Bus alerts · urgent" for an urgent one, else "Bus alerts"; the body whole
     *  (big-text style); an Acknowledge button while the alert is RAISED; [silent] = an update without a sound or a
     *  heads-up (adopted, acknowledged). A repeat that is not silent alerts again. */
    private fun busNotification(rec: AlertRecord, body: String, silent: Boolean) = synchronized(busLock) {
        val nm = channels()
        val urgent = rec.severity == Severity.URGENT
        val channel = if (urgent) CHANNEL_BUS_URGENT else CHANNEL_BUS
        if (shadeOff(nm, channel))
            Log.w("bastion", "bus alert ${rec.id}: the phone will not show it — notifications are off for Damage or for its ${if (urgent) "Bus alerts · urgent" else "Bus alerts"} channel")
        val b = NotificationCompat.Builder(this, channel)
            .setSmallIcon(R.drawable.ic_damage)
            .setContentTitle(if (urgent) "Bus alert · urgent" else "Bus alert")
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))     // never cut to one line
            .setPriority(if (urgent) NotificationCompat.PRIORITY_HIGH else NotificationCompat.PRIORITY_DEFAULT)
            .setSilent(silent)
            .setOnlyAlertOnce(silent)
            .addExtras(android.os.Bundle().apply { putLong(EXTRA_EPISODE, rec.episode) })
        if (rec.state == AlertState.RAISED)
            b.addAction(0, "Acknowledge", ackIntent(rec.id, rec.episode))
        nm.notify(BUS_TAG + rec.id, BUS_NOTIF_ID, b.build())
    }

    /** The Acknowledge button's intent: this service with [ACTION_ACK], the alert's id and episode. The pair is also
     *  the intent's DATA, so two alerts never share one PendingIntent: the platform matches a PendingIntent by its
     *  request code and its intent WITHOUT the extras, and FLAG_UPDATE_CURRENT would hand one alert's button the other's
     *  extras on a request-code collision. */
    private fun ackIntent(id: String, episode: Long): PendingIntent =
        PendingIntent.getService(this, 31 * id.hashCode() + episode.hashCode(),
            Intent(this, ShellService::class.java).setAction(ACTION_ACK)
                .setData(android.net.Uri.Builder().scheme("damage-ack").opaquePart("$id/$episode").build())
                .putExtra(EXTRA_ALERT_ID, id).putExtra(EXTRA_EPISODE, episode),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The answer to an Acknowledge tap, on the notification it came from: the shown notification of [id] — when it is
     *  still [episode]'s — is posted again silently with [text] under its title, and without its button unless
     *  [keepButton] (a tap that may work later). A notification gone or of a newer episode is left alone, said. */
    private fun ackAnswer(id: String, episode: Long, text: String, keepButton: Boolean) = synchronized(busLock) {
        val nm = channels()
        val shown = nm.activeNotifications.firstOrNull { it.id == BUS_NOTIF_ID && it.tag == BUS_TAG + id }
        if (shown == null) {
            Log.i("bastion", "Acknowledge $id: $text — its notification is no longer shown")
            return@synchronized
        }
        val showing = shown.notification.extras.getLong(EXTRA_EPISODE, -1L)
        if (showing != episode) {
            Log.i("bastion", "Acknowledge $id episode $episode: $text — the notification shows episode $showing now; left as it is")
            return@synchronized
        }
        val b = Notification.Builder.recoverBuilder(this, shown.notification).setSubText(text).setOnlyAlertOnce(true)
        if (!keepButton) b.setActions()
        nm.notify(BUS_TAG + id, BUS_NOTIF_ID, b.build())
    }

    /** "Home unreachable" (build W): one fixed id, no action; [silent] = an update without a sound or a heads-up. */
    private fun homeNotification(text: String, silent: Boolean) {
        val nm = channels()
        if (shadeOff(nm, CHANNEL_HOME))
            Log.w("bastion", "home unreachable: the phone will not show it — notifications are off for Damage or for its Home unreachable channel")
        nm.notify(HOME_NOTIF_ID,
            NotificationCompat.Builder(this, CHANNEL_HOME)
                .setSmallIcon(R.drawable.ic_damage)
                .setContentTitle("Home unreachable")
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(silent)
                .setOnlyAlertOnce(silent)
                .build())
    }

    /** The low-battery latch closed at [pct] (`Shell.onGlassesBattery`). One fixed id, so a later one
     *  replaces it and the latch opening again can withdraw it. A phone that will not show it — the
     *  app's notifications off, or this channel switched off — is said in the log, and the answer
     *  (false) makes the shell's `lowbatt` note say so (R2, RG-3; it used to claim the phone beside a
     *  journal line of ours that said the opposite): `notify()` does nothing there, with no error. */
    private fun batteryNotification(pct: Int, simulated: Boolean): Boolean {
        val nm = channels()
        val channelOff = nm.getNotificationChannel(CHANNEL_BATTERY)?.importance == NotificationManager.IMPORTANCE_NONE
        val shown = !channelOff && NotificationManagerCompat.from(this).areNotificationsEnabled()
        if (!shown)
            Log.w("service", "glasses battery $pct%: the phone will not show it — notifications are off for Damage or for its Glasses battery channel")
        val text = "Below 20% and not charging. Said once per discharge."
        nm.notify(BATTERY_NOTIF_ID,
            NotificationCompat.Builder(this, CHANNEL_BATTERY)
                .setSmallIcon(R.drawable.ic_damage)
                .setContentTitle("Glasses battery $pct%" + if (simulated) " (simulator)" else "")
                .setContentText(text)
                // R2 (RG-7): as `urgentNotification` does — collapsed, one line is cut and nothing expands
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build())
        return shown
    }

    private fun buildNotification(text: String): Notification {
        channels()
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_damage)
            .setContentTitle("Damage")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))     // R-b F: the health sentence, never cut to one line
            .setOngoing(true)
            .build()
    }

    private fun updateNotification(text: String) {
        channels().notify(NOTIF_ID, buildNotification(text))
    }

    /** Playback engaged (a user action, never boot): the service takes the
     *  mediaPlayback foreground type too. A refusal is logged loudly — the
     *  connectedDevice type keeps the service alive either way. */
    @Volatile private var mediaTypeOn = false
    private fun promoteToMediaPlayback() {
        if (mediaTypeOn || destroyed) return
        try {
            startForeground(NOTIF_ID, buildNotification(displayStatus()),
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                    android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            mediaTypeOn = true
            Log.i("service", "foreground types: connectedDevice | mediaPlayback")
        } catch (e: Exception) {
            Log.e("service", "the mediaPlayback foreground type was refused — playback continues under connectedDevice", e)
        }
    }

    /** §9.3: serious display-path errors become PHONE notifications — the only
     *  alert path that works when the display itself is broken. */
    private val urgentIds = java.util.concurrent.atomic.AtomicInteger(0)

    /** A logged ERROR (verdict 21): a glass notice through the running shell
     *  plus the log; the phone notification only when the Global switch is on. */
    private fun errorNotice(tag: String, message: String) {
        val sh = shell
        if (sh != null && sh.settings.phoneNotifications) { urgentNotification(tag, message); return }
        if (sh == null) { urgentNotification(tag, message); return }   // no shell to show it on glass: the phone is the only channel
        try { sh.services.notifyInternal(tag, message) } catch (e: Exception) { android.util.Log.w("damage/service", "glass notice failed: ${e.message}") }
    }

    private fun urgentNotification(source: String, body: String) {
        channels().notify(
            // a rolling id well clear of NOTIF_ID (R3 note: the millis-derived
            // id could collide with the foreground notification)
            1_000 + (urgentIds.incrementAndGet() % 64),
            NotificationCompat.Builder(this, CHANNEL_URGENT)
                .setSmallIcon(R.drawable.ic_damage)
                .setContentTitle("Damage: $source")
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .build(),
        )
    }

    companion object {
        private const val NOTIF_ID = 1
        /** Build Q (L): the day files of the log, in the app's own storage. */
        private const val LOG_DIR = "logs"
        /** The process's one day-file writer (see onCreate). */
        @Volatile private var dayLog: wm.damage.core.util.DayLog? = null
        /** 0.64: the low-battery notification. 1 is the foreground notification, 1000-1063 the urgent
         *  ones, 0xD02E the boot receiver's. */
        private const val BATTERY_NOTIF_ID = 2
        /** Build W: every bus alert's notification (one per alert, by its tag), and "home unreachable". */
        private const val BUS_NOTIF_ID = 3
        private const val HOME_NOTIF_ID = 4
        private const val BUS_TAG = "bastion:"
        private const val CHANNEL = "damage"
        private const val CHANNEL_URGENT = "damage-urgent"
        private const val CHANNEL_BATTERY = "damage-battery"
        private const val CHANNEL_BUS = "damage-bus"
        private const val CHANNEL_BUS_URGENT = "damage-bus-urgent"
        private const val CHANNEL_HOME = "damage-home"
        /** The Acknowledge button's intent (build W). */
        private const val ACTION_ACK = "wm.damage.phone.ACK"
        private const val EXTRA_ALERT_ID = "wm.damage.phone.alertId"
        private const val EXTRA_EPISODE = "wm.damage.phone.episode"
        /** Build W, package F: the learned bus position, under `noBackupFilesDir` (never in a backup). */
        private const val PLACE_FILE = "bus-place.txt"
        private const val ERROR_NOTICE_GAP_MS = 10_000L
        /** Distinct error notices one tag may raise per gap; the rest stay in logcat. */
        private const val ERROR_NOTICES_PER_TAG = 3
    }
}

/** Runtime configuration: baked BuildConfig defaults, overridable in prefs. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("damage", Context.MODE_PRIVATE)

    enum class Target { SIM, GLASSES }

    val host: String get() = p.getString("host", BuildConfig.SERVER_HOST)!!
    val token: String get() = p.getString("token", BuildConfig.DAMAGE_TOKEN)!!
    val contentPort: Int get() = p.getInt("contentPort", BuildConfig.CONTENT_PORT)
    val transportPort: Int get() = p.getInt("transportPort", BuildConfig.TRANSPORT_PORT)
    val replicaPort: Int get() = p.getInt("replicaPort", BuildConfig.REPLICA_PORT)
    /** The PC's media endpoint (MUSIC.md §6.3). */
    val mediaPort: Int get() = p.getInt("mediaPort", BuildConfig.MEDIA_PORT)

    /** SIM until flash day. GLASSES is the real BLE path. */
    val target: Target
        get() = if (p.getBoolean("targetGlasses", false)) Target.GLASSES else Target.SIM

    /** Serve the transport seam so a PC shell can take over. Default on. */
    val seamServer: Boolean get() = p.getBoolean("seamServer", true)

    /** The pair's addresses and advertised names from the last successful
     *  connect: the scan filter (works with the screen off), and accepted
     *  next to the advertised-name match. */
    val leftAddress: String? get() = p.getString("leftAddr", null)
    val rightAddress: String? get() = p.getString("rightAddr", null)
    val leftName: String? get() = p.getString("leftName", null)
    val rightName: String? get() = p.getString("rightName", null)

    fun rememberPair(r: BleTransport.Remembered) = p.edit()
        .putString("leftAddr", r.leftAddress).putString("rightAddr", r.rightAddress)
        .putString("leftName", r.leftName).putString("rightName", r.rightName).apply()

    fun setTargetGlasses(on: Boolean) = p.edit().putBoolean("targetGlasses", on).apply()
    fun set(key: String, value: String) = p.edit().putString(key, value).apply()

    /** The battery-exemption dialog was shown once; never nag again — the
     *  missing grant stays visible in the status line instead. */
    val dozeAsked: Boolean get() = p.getBoolean("dozeAsked", false)
    fun setDozeAsked() = p.edit().putBoolean("dozeAsked", true).apply()

    /** Build W (the spec's §2(d), the lead's decision B.3): the phone's own rows of the Settings category "Bastion" —
     *  kept here only, never in ShellSettings. `Phone · alerts`: the bus alerts in the phone's shade. */
    val phoneAlerts: Boolean get() = p.getBoolean("phoneAlerts", true)
    fun setPhoneAlerts(on: Boolean) = p.edit().putBoolean("phoneAlerts", on).apply()

    /** `Home unreachable`: minutes without a word from home (while the phone is online) before it is said; 0 = off. */
    val homeUnreachableMin: Int get() = p.getInt("homeUnreachableMin", 10)
    fun setHomeUnreachableMin(min: Int) = p.edit().putInt("homeUnreachableMin", min).apply()

    /** Build W, package F (G.5): `Presence · location` — the phone's own position as the second signal of
     *  `damage.phone`. On by default; nothing runs until precise location is allowed all the time. */
    val presenceLocation: Boolean get() = p.getBoolean("presenceLocation", true)
    fun setPresenceLocation(on: Boolean) = p.edit().putBoolean("presenceLocation", on).apply()

    companion object {
        /** The `Home unreachable` row's options, and their minutes (off = 0). */
        val HOME_UNREACHABLE_OPTIONS = listOf("off", "5 min", "10 min", "15 min", "30 min")
        fun homeUnreachableLabel(min: Int): String = if (min <= 0) "off" else "$min min"
        fun homeUnreachableMinutes(label: String): Int = if (label == "off") 0 else label.removeSuffix(" min").toInt()
    }
}
