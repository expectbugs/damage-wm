package wm.damage.core

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC; these are the test rigs'
 * clocks, nothing here contacts a device.
 *
 * A shell rig reads ONE clock: the shell (its `TimeBase`), the transport's `clock` and event stamps, the model's wake loop,
 * a window core's clock and the rig's own waits. [VirtualTime] is a scheduler the test steps (`kotlinx-coroutines-test`):
 * the shell's coroutines and the transport's run on it, its time moves only when the rig moves it, and a wait of 30 s
 * costs what the work in it costs. [RealTime] is the system's clock and real threads, as every rig had before — kept for
 * a test that needs real elapsed time or a second real thread (a hook that sleeps on the loop).
 * A wait on the stepped clock looks once a step ([VirtualTime.STEP_MS]): a state that begins and ends inside one step is
 * never seen by it. A shell that runs without pause holds the stepped clock at one instant, so its wait would never give
 * up: past [VirtualTime.SPIN_READS] reads of the clock at one instant every further read there throws, which ends the
 * spinning task, the rig's scopes are cancelled, and the wait that is running fails with the guard's message and the
 * count (the guard). That wait's own message is not built: what it reads (a journal, a log) may have grown without bound
 * in the spin. The stack trace names the wait.
 * A test body suspended on something that never comes (outside the rig's waits) leaves `runTest` running the next task
 * due, so the clock jumps from one periodic turn of the shell or the transport to the next without end; past
 * [VirtualTime.RUNAWAY_MS] of the stepped clock the test's job and the rig's scopes are cancelled and the test fails with
 * the second guard's message.
 *
 * From the first `runTest` in a JVM on, the library keeps every coroutine failure no handler took, from any test, and
 * fails the `runTest` running then or, if none is, the next one to start (`UncaughtExceptionsBeforeTest`). Such a red
 * names the test that was running, not the one that left the failure: its suppressed trace names the origin. A test that
 * fails a coroutine on purpose takes its own out (`UncaughtRecordTest`).
 */

import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import wm.damage.core.app.CoreExecutor
import wm.damage.core.app.MemoryRecord
import wm.damage.core.shell.Persistence
import wm.damage.core.shell.Shell
import wm.damage.core.util.TimeBase

/** A shell rig's one clock, the scopes its shell and model run on, and its waits on that clock. */
internal sealed class RigTime : TimeBase {
    /** A scope of one rig's own — its shell, its transport and its model's wake loop — that the rig's close ends. */
    abstract fun newScope(): CoroutineScope
    /** A window core's blocking work (Music's library calls). */
    abstract val io: CoroutineDispatcher
    /** The shell's store at [file], its writes where this clock's rig sees them. */
    abstract fun persistence(file: Path): Persistence
    /** Where a window's in-memory record runs its ops ([MemoryRecord]). */
    abstract val recordExecutor: CoreExecutor

    /** [cond] until it holds, deciding on the evaluation that ended the wait (`WaitTest.kt`); [message] is built when the
     *  wait gives up after [maxMs] of this clock, and only then (never once the stepped clock's guard has failed the rig). */
    abstract suspend fun until(maxMs: Long, message: () -> String, cond: () -> Boolean)

    /** [block] evaluated once on [shell]'s loop ([Shell.readOnLoopForTest]): a throw inside it comes back here as itself,
     *  not as the loop's fault; at a loop that is not alive it runs at once, and at one that stops before the read's turn
     *  where the loop drops it. Not answered within [ONLOOP_MS] of this clock, it fails with [report]. Called on the
     *  test's own thread, never from the loop. */
    abstract fun <T> onLoop(shell: Shell, report: () -> String, block: () -> T): T

    /** [Shell.waitIdle] on this clock: ONE evaluation of [cond] on the loop while the shell is idle apart from it. */
    abstract suspend fun waitIdle(shell: Shell, maxMs: Long, message: () -> String, beside: () -> Boolean = { true }, cond: () -> Boolean)

    /** Fails with the guard's message once the stepped clock's guard has failed the rig; nothing on real time. For a helper
     *  that waits by a `delay` of its own, before it samples the loop again: [Shell.sampleIdle] at a loop the guard ended
     *  is never answered. */
    open fun checkRunning() {}

    companion object {
        /** An [onLoop] read that is not answered in this long fails (a failure's bound, never a decision). */
        const val ONLOOP_MS = 10_000L
        internal val running = ThreadLocal<VirtualTime?>()

        /** The clock of the [virtualTest] running on this thread; a real one outside it. */
        fun current(): RigTime = running.get() ?: RealTime
    }
}

/**
 * The test's scheduler as the rig's clock. Time starts at [BASE_MS] (a fixed epoch time, so a shell's "never" of 0 is
 * as far back as on a host) and moves only by [advance] or by a `delay` the test body suspends in (runTest then runs
 * every task due before the body's own, in time order). A wait evaluates its condition once a step and steps [STEP_MS].
 */
internal class VirtualTime(test: TestScope) : RigTime() {
    private val s = test.testScheduler
    override fun millis(): Long = BASE_MS + now()
    override fun nanos(): Long = BASE_NS + now() * 1_000_000
    private val bg = test.backgroundScope
    /** The parent of every scope [newScope] makes: a child of the background scope, so the test's end ends it. The first
     *  guard cancels it when it trips, so the periodic work of a spin it has named does not run on to the second guard's
     *  bound; the second guard's own task is not under it. */
    private val rigs = SupervisorJob(bg.coroutineContext[Job])
    /** The guard: the reads of this clock at [instant]; [spin] once they passed [SPIN_READS]. */
    @Volatile private var instant = Long.MIN_VALUE
    private val reads = java.util.concurrent.atomic.AtomicLong()
    @Volatile private var spin: String? = null

    /** The scheduler's time. Every turn of the shell's loop reads it, so a shell that runs without pause — inside one task
     *  that never yields (the loop draining a channel its own pump keeps filling) or across tasks of the scheduler —
     *  reads it without end at one instant. Past [SPIN_READS] reads there every further read at that instant throws: the
     *  spinning task ends (the loop catches an error in a handler, and its next read throws again), the scheduler gives
     *  the step back, and the wait reports. A count of dispatches would not see the loop's own spin: it dispatches
     *  nothing. */
    private fun now(): Long {
        val t = s.currentTime
        if (t != instant) { instant = t; reads.set(0) }
        val n = reads.incrementAndGet()
        if (n > SPIN_READS) {
            val why = spin ?: ("the shell is running without pause: $n reads of the rig's clock at virtual ms $t, no time " +
                "passing (the guard's limit $SPIN_READS)").also { spin = it; rigs.cancel(CancellationException(it)) }
            throw AssertionError(why)
        }
        return t
    }

    /** The guard has failed the rig: the wait that is running fails with the guard's message. Its own message is not
     *  built: what a test's message reads (a journal, a log, a record list) may have grown without bound in the spin, and
     *  reading that whole could take the test JVM's heap and with it every result of the run. */
    private fun spun() {
        val why = spin ?: return
        reads.set(0)                      // the test's own reads of the clock after this (its rig's close) are not the shell's
        throw AssertionError("$why — the wait's own message is not built after a spin; the stack trace names the wait")
    }
    override fun checkRunning() = spun()
    /** A child of [rigs], under the test's background scope: the shell's ticks, the transport's maintenance and the wake
     *  loop never end; the rig's close ends them, the first guard's trip, and the test's end at the latest. Its dispatcher
     *  is the test's; an uncaught failure in it fails the test. */
    override fun newScope(): CoroutineScope = CoroutineScope(bg.coroutineContext + SupervisorJob(rigs))
    override val io: CoroutineDispatcher = StandardTestDispatcher(s)
    private var stepping = false

    /** Every task due before [ms] from now runs, in time order, then every task due at that time. */
    fun advance(ms: Long) {
        check(!stepping) { "the rig's clock stepped from inside a step (a wait or a loop read from a task the scheduler runs)" }
        stepping = true
        try { s.advanceTimeBy(ms); s.runCurrent() } finally { stepping = false }
    }

    override suspend fun until(maxMs: Long, message: () -> String, cond: () -> Boolean) {
        val end = s.currentTime + maxMs
        spun()
        var ok = cond()
        while (!ok && s.currentTime < end) { advance(STEP_MS); spun(); ok = cond() }
        if (!ok) throw AssertionError(message())
    }

    /** The loop and the test share this one thread, so [Shell.readOnLoopForTest]'s "asked from the loop itself" holds
     *  for a read asked while a turn is suspended: it would run there, mid-turn. No turn suspends in these rigs (the
     *  transports' `submit` returns without suspending; the shell's other suspending calls run in launches of their own). */
    override fun <T> onLoop(shell: Shell, report: () -> String, block: () -> T): T {
        spun()                            // a loop the guard ended is not alive: the read would answer from the stopped shell
        val out = shell.readOnLoopForTest(block)
        if (!out.isDone) { advance(0); spun() }
        val end = s.currentTime + ONLOOP_MS
        while (!out.isDone && s.currentTime < end) { advance(STEP_MS); spun() }
        if (!out.isDone) throw AssertionError("a read on the shell's loop was not answered in $ONLOOP_MS virtual ms — ${report()}")
        return unwrapped { out.get() }
    }

    override suspend fun waitIdle(shell: Shell, maxMs: Long, message: () -> String, beside: () -> Boolean, cond: () -> Boolean) {
        suspend fun once(): Boolean {
            if (!beside()) return false
            val got = shell.sampleIdle { runCatching(cond) } ?: return false
            return got.getOrThrow()
        }
        val end = s.currentTime + maxMs
        spun()
        var ok = once()
        while (!ok && s.currentTime < end) { advance(STEP_MS); spun(); ok = once() }
        if (!ok) throw AssertionError(message())
    }

    /** Persistence's writes and a record's ops run in the step that hands them in. Not as a task of their own on the
     *  scheduler: it runs every step on the test's one thread, and the shutdown's save and a record's first read wait
     *  on their task from that thread. A task handed in by a running task runs inside it; the real single thread
     *  runs it after. */
    private val inStep = Executor { it.run() }
    override fun persistence(file: Path): Persistence = Persistence(file, inStep)
    override val recordExecutor: CoreExecutor = CoreExecutor("damage-core-rig", inStep)

    companion object {
        /** 2023-11-14 22:13:20 UTC: any fixed time far from 0. */
        const val BASE_MS = 1_700_000_000_000L
        const val BASE_NS = 1_000_000_000_000_000L
        /** A wait's step on the clock, in ms. */
        const val STEP_MS = 4L
        /** The guard's limit: reads of the clock at one instant. Measured: the most a green test of the three stepped classes
         *  reaches is 10,399 (WindowListShellTest's room table; 7,320 the next; the K12S3a select test not counted); this is
         *  about 96 times that. A spin passes it in seconds (measured: 3.5 s and 14.6 s of a test's run, the two spins of
         *  record). */
        const val SPIN_READS = 1_000_000L
        /** The second guard's bound: the stepped clock's time since the test began, in ms (4 h). Measured: the most a green
         *  stepped test passes is 150.6 s (OracleWalkTest's K3F walk, over the 420 stepped tests of the 14 stepped
         *  classes); this is about 96 times that, the first guard's multiple. The runaway of record held about 250 MB of
         *  the test worker's 512 MiB heap at 10 h, so it ends here far inside the heap. */
        const val RUNAWAY_MS = 14_400_000L
    }
}

/** The system's clock and real threads: the shell on `Dispatchers.Default`, the waits polling every 5 ms of the wall. */
internal object RealTime : RigTime() {
    override fun millis(): Long = System.currentTimeMillis()
    override fun nanos(): Long = System.nanoTime()
    override fun newScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    override val io: CoroutineDispatcher get() = Dispatchers.IO
    /** The store's own writer thread, as on the hosts. */
    override fun persistence(file: Path): Persistence = Persistence(file)
    override val recordExecutor: CoreExecutor get() = MemoryRecord.SHARED

    override suspend fun until(maxMs: Long, message: () -> String, cond: () -> Boolean) = waitUntil(maxMs, 5, message, cond)

    override fun <T> onLoop(shell: Shell, report: () -> String, block: () -> T): T = unwrapped {
        try { shell.readOnLoopForTest(block).get(ONLOOP_MS, TimeUnit.MILLISECONDS) }
        catch (e: TimeoutException) { throw AssertionError("a read on the shell's loop was not answered in $ONLOOP_MS ms — ${report()}", e) }
    }

    override suspend fun waitIdle(shell: Shell, maxMs: Long, message: () -> String, beside: () -> Boolean, cond: () -> Boolean) =
        shell.waitIdle(maxMs, 5, message, beside, cond)
}

/** A read's answer from its future; a throw inside the read's block comes back as itself, not wrapped. */
internal inline fun <T> unwrapped(get: () -> T): T = try { get() } catch (e: ExecutionException) { throw e.cause ?: e }

/** A test on [VirtualTime]: a rig built inside [body] reads the test's scheduler (`RigTime.current()`). The bound is real
 *  time, a harness bound only (the gate's outer bound supervises the run); no wait inside decides on it.
 *  The second guard: a background task due [VirtualTime.RUNAWAY_MS] after the start, started at once (no dispatch of its
 *  own) and ended with the test, so a green test never runs it. When it runs it cancels the test's job, so a suspension
 *  the body can be cancelled in ends at once, and the background scope, which is not a child of the test's job: the
 *  rig's scopes under it end, which also ends a shell stop that waits on a loop that has gone (`Shell.stop` waits on
 *  its scope's end as well, in a `NonCancellable` block of the keeper's). What the body throws then, or its return,
 *  comes back to `runTest` as the guard's `AssertionError`, with the body's own earlier failure, if it had one, in the
 *  message. */
internal fun virtualTest(body: suspend TestScope.() -> Unit): TestResult = runTest(timeout = 30.minutes) {
    RigTime.running.set(VirtualTime(this))
    val test = coroutineContext.job
    var ranAway: String? = null
    backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
        delay(VirtualTime.RUNAWAY_MS)
        val why = "the stepped clock ran ${VirtualTime.RUNAWAY_MS / 3_600_000} h ahead while the test's body was suspended: " +
            "a wait outside the rig's waits that never returns"
        ranAway = why
        test.cancel(CancellationException(why))
        backgroundScope.cancel(CancellationException(why))
    }
    try { body() }
    catch (e: Throwable) {
        val why = ranAway ?: throw e
        throw AssertionError(if (e is CancellationException) why else "$why; the body had failed before it: ${e.message}", e)
    }
    finally { RigTime.running.remove() }
    ranAway?.let { throw AssertionError(it) }       // the body returned, released by the end of the rig's scopes
}
