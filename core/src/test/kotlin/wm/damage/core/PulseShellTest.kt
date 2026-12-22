package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.motion.Motion
import wm.damage.core.shell.PulseChain
import wm.damage.core.shell.PulseLook
import wm.damage.core.shell.Shell
import wm.damage.core.sim.GlassFirmwareSim
import wm.damage.core.transport.Arm
import wm.damage.core.transport.FlushRequest
import wm.damage.core.transport.LadderRecord
import wm.damage.core.transport.pulse
import wm.damage.core.windows.music.Mode
import wm.damage.core.windows.music.MusicWindow
import wm.damage.core.windows.music.PlayState
import wm.damage.core.windows.music.SimMusicPlayer
import wm.damage.core.windows.music.VizData
import wm.damage.core.wire.AaFrame
import wm.damage.core.wire.CfwModes
import wm.damage.core.wire.EvenHubMsg
import wm.damage.core.wire.Pb

/**
 * Build C4 K5 (`FIRMWARE.md` §8.6, §8.9, §8.11; decisions D84): Global Pulse through the whole phone's half — the real
 * shell and transport over the glasses model, the Music window as the source of beats.
 *
 * Testing safety: no sound and no player process — the player is [SimMusicPlayer] over its in-memory sink, the library is
 * [MusicLaneShellTest.Lib] (two tracks written here, no file, no database), the beats are [VizData] written in the test
 * ([beats]), and the link is [StartRig] over [GlassFirmwareSim]: nothing is contacted.
 */
class PulseShellTest {
    private val rigs = ArrayList<Rig>()
    /** A rig on the stepped clock ended with its test (the test's scope ends every coroutine of it); one on real time is
     *  stopped here. */
    @AfterTest fun clean() { for (r in rigs) { if (r.vt === RealTime) runBlocking { r.keeper.stop() }; r.scope.cancel(); r.tmp.toFile().deleteRecursively() } }

    private fun beats(everyMs: Int, n: Int = 70, from: Int = 250) = VizData(1, 0, 0, ByteArray(0), 0, ByteArray(0), IntArray(n) { from + it * everyMs })

    private companion object { /** The image message's data field holding a 16-byte mode 26 sub 9. */ const val PULSE_16 = "42101a09" }

    /** Beats as the analyser writes them: on its frames of 512 samples at 22,050 Hz, each ±1 frame off 120 a minute. */
    private fun analysed() = java.util.Random(7).let { r -> (512_000.0 / 22_050).let { f ->
        VizData(1, 0, 0, ByteArray(0), 0, ByteArray(0), IntArray(70) { Math.round((Math.round((250 + it * 500.0) / f) + r.nextInt(3) - 1) * f).toInt() }) } }

    /** What the shell asked of the transport, in order: a PULSE, a count 0, a brightness write, the lease let go. [paced]:
     *  the product's own pacing, where nothing pumps for seconds (an instant rig's polls pump every 60 ms). */
    private class Link(sim: GlassFirmwareSim, scope: CoroutineScope, file: java.nio.file.Path, val asked: CopyOnWriteArrayList<String>, paced: Boolean,
                       clock: () -> Long) :
        StartRig(sim, scope, clock = clock, instantPacing = !paced, c1StageFile = file) {
        /** Every flush, in order: "pulse", "end", or "frame" for any other. */
        val flushes = CopyOnWriteArrayList<String>()
        /** Every flush's label, in order ("STAGE": a piece of a staged record; "PULSE"). */
        val labels = CopyOnWriteArrayList<String>()
        /** The first flush this accepts holds the acks from its own on ([holdAcks]). */
        @Volatile var holdFrom: ((FlushRequest) -> Boolean)? = null
        /** A PULSE's or a count 0's submit throws, as one into a session that is ending does. */
        @Volatile var pulseThrows = false
        val tries = CopyOnWriteArrayList<Long>()
        /** PULSEs taken and never answered in their session: the ids given. */
        @Volatile var swallow = false
        val swallowed = CopyOnWriteArrayList<Long>()
        override suspend fun submit(flush: FlushRequest): Long {
            labels += flush.label
            if (holdFrom?.invoke(flush) == true) { holdFrom = null; holdAcks = true }
            if (flush.tail.none { CfwModes.carriesPulse(it) }) { flushes += "frame"; return super.submit(flush) }
            if (pulseThrows) { tries += nowMs(); throw IllegalStateException("the session is ending") }
            val what = if (flush.tail.single().contentEquals(Motion.pulseEnd())) "end" else "pulse"
            asked += what + (if (flush.ops.isEmpty()) "" else " with ops"); flushes += what
            if (swallow) return (900_000L + swallowed.size).also { swallowed += it }
            return super.submit(flush)
        }
        /** The answer of a flush of an older session, refused, reaching the shell now. */
        fun late(id: Long) = check(_events.tryEmit(wm.damage.core.transport.TransportEvent.FlushDone(id, false, 60, 51, "ImgResCmd status 5")))
        /** Image acks on their way, held by hand. */
        @Volatile var holdAcks = false
        private val heldAcks = CopyOnWriteArrayList<Pair<Arm, ByteArray>>()
        fun letAcksGo() { holdAcks = false; for ((a, p) in heldAcks) deliver(a, p); heldAcks.clear() }
        /** The same, each ack a radio's while after the one before. */
        suspend fun letAcksGoInTurn() { while (heldAcks.size > 1) { heldAcks.removeAt(0).let { (a, p) -> deliver(a, p) }; delay(50) }; letAcksGo() }
        /** Set: the lease's release waits, the state still saying held. */
        @Volatile var leaseGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
        /** The glasses answer every PULSE as their Silent Mode answers every frame (§36: the image ack's status 5), and
         *  nothing else so. The model handles the write inside the call, so the next image ack is this one's. */
        @Volatile var refusePulses = false
        private val ackOfPulse = java.util.concurrent.atomic.AtomicBoolean()
        override suspend fun writeArm(arm: Arm, packet: ByteArray) {
            if (refusePulses && arm == Arm.LEFT && PULSE_16 in packet.joinToString("") { "%02x".format(it) }) ackOfPulse.set(true)
            super.writeArm(arm, packet)
        }
        init {
            onNotify = { arm, p ->
                val f = AaFrame.Reassembler {}.offer(p)
                val ack = f != null && f.sid == EvenHubMsg.SID && f.payload.copyOf(2).contentEquals(Pb.v(1, EvenHubMsg.CMD_IMAGE + 1))
                if (ack && holdAcks) { heldAcks += arm to p; null }
                else if (!ack || !ackOfPulse.compareAndSet(true, false)) p
                else {
                    f!!
                    val body = f.payload.copyOf()
                    check(body[body.size - 2].toInt() == 8 shl 3) { "the image ack ends in its status (field 8)" }
                    body[body.size - 1] = 5
                    AaFrame.frame(f.seq, EvenHubMsg.SID, EvenHubMsg.FLAG_ACK, body, AaFrame.TYPE_RESPONSE).single()
                }
            }
        }
        override fun setBrightness(auto: Boolean, level: Int) { asked += "brightness ${if (auto) "auto" else level}"; super.setBrightness(auto, level) }
        override suspend fun setLeaseWanted(wanted: Boolean) { asked += "lease $wanted"; if (!wanted) flushes += "lease false"; leaseGate?.await(); super.setLeaseWanted(wanted) }
    }

    private class Got(val at: Long, val image: ByteArray) {
        val end get() = image.contentEquals(Motion.pulseEnd())
        val t0 get() = (0 until 4).fold(0) { a, k -> a or ((image[2 + k].toInt() and 0xFF) shl (8 * k)) }
        val depth get() = image[12].toInt()
    }

    private inner class Rig(stage: Int, features: Int = 0x3dff, paced: Boolean = false, spotify: String? = null, viz: VizData = beats(500),
                            /** The rig's one clock: the test's scheduler inside [virtualTest], else the system's. */
                            val vt: RigTime = RigTime.current()) {
        val scope = vt.newScope()
        val tmp = Files.createTempDirectory("damage-pulse")
        val clock: () -> Long = vt::millis
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.conformanceBrightness(50) }
        val asked = CopyOnWriteArrayList<String>()
        val t = Link(sim, scope, tmp.resolve("c1-stage").also { f -> Files.writeString(f, LadderRecord(stage = stage, sessionKib = 256).encode()) }, asked, paced, clock)
            .also { it.eventClock = clock }
        val journal = tmp.resolve("journal.jsonl")
        val ct = wm.damage.core.comp.CachedText(FakeText())
        val shell = Shell(ct, t, vt.persistence(tmp.resolve("state.json")), journal, scope, vt) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val keeper = wm.damage.core.shell.ShellKeeper(shell, t, scope, retryPauseMs = 100)
        val lib = MusicLaneShellTest.Lib()
        val vizAsked = CopyOnWriteArrayList<Int>()
        val player = SimMusicPlayer(lib, clock, spotify)
        val win = MusicWindow(ct, lib, player, scope, clock = clock, io = vt.io, recordExecutor = vt.recordExecutor)
        /** Every image on LEFT that carries a PULSE, whole, with the time it was handled. */
        val got = CopyOnWriteArrayList<Got>()

        init {
            rigs += this
            sim.imageObserver = { arm, img -> if (arm == Arm.LEFT && CfwModes.carriesPulse(img)) got += Got(clock(), img.copyOf()) }
            shell.register(win)
            lib.vizFor = { id -> vizAsked += id; viz }
            t.devProbe("c1", "$stage")
            scope.launch { while (true) { synchronized(sim) { val now = clock(); for (a in Arm.entries) sim.conformanceWake(a, now) }; delay(4) } }
        }
        fun notes(kind: String): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it }.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }
        fun <T> onLoop(block: () -> T): T = vt.onLoop(shell, { shell.quiescenceReport() }, block)
        suspend fun until(what: String, maxMs: Long = 30_000, cond: () -> Boolean) =
            vt.until(maxMs, { "$what — asked $asked; pulse ${notes("pulse").takeLast(6)}; faults ${notes("fault").takeLast(4)}" }, cond)
        fun pulses() = got.count { !it.end }
        fun ends() = got.count { it.end }
        fun row() = onLoop { shell.settingsWindowForTest().rowsForTest("Global").firstOrNull { it.first == "Pulse" }?.second }
        /** What the line under the row adds: why nothing is sent, "" while a schedule runs. */
        fun why() = onLoop { shell.settingsWindowForTest().hintForTest("Pulse") }.removePrefix("tap to adjust").removePrefix(" · ")
        suspend fun up(look: PulseLook, brightness: Int? = 60) {
            keeper.start(); until("start") { t.state.value.started && shell.isQuiescent() }
            shell.updateSettings { it.copy(cachedText = "on", pulse = look, brightnessAuto = brightness == null, brightness = brightness ?: 60) }
            until("the atlas goes live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
        }
        /** Settings opened and at rest: nothing of the player's on the glass, and no frame of the opening still on its way. */
        suspend fun settingsInFront() {
            onLoop { shell.services.openWindow("settings", null) }
            var since = 0L
            until("Settings shows, quiet for half a second") {
                val quiet = shell.isQuiescent() && onLoop { shell.currentWindowId() } == "settings"
                val now = clock()
                if (!quiet) since = 0L else if (since == 0L) since = now
                quiet && now - since >= 500
            }
        }
        suspend fun play() { onLoop { player.playQueue(lib.tracks.map { it.ref() }, 0, Mode.QUEUE, "test") }; until("playing") { player.state.play == PlayState.PLAYING } }
    }

    /** §8.9, D84 items 4, 7, 8, 10: at stage 7 with the row on, Main in front and Music never opened, the beats of what
     *  Damage's own player plays go out — each PULSE alone (16 B, its own image), a stretch at most every few seconds, its
     *  t0 ≤ 0, on the track's beats as heard (his `Lyrics offset`, 300 ms here); both lenses post the swell and return to
     *  their level. A pause, a seek, the next track and the row off each end it with one count 0. */
    @Test
    fun theBeatsGoOutWhicheverWindowIsInFrontAndEachStopEndsThem_8_9(): Unit = virtualTest {
        val r = Rig(7, viz = beats(1_000))
        r.up(PulseLook.SWELL20)
        r.onLoop { r.win.appSettings().first { it.name == "Lyrics offset" }.apply("+300 ms") }
        assertTrue(r.t.state.value.pulse, "stage 7: ${r.notes("keeper")}")
        assertEquals("Swell 20 % (idle)" to PulseChain.NOTHING_PLAYS, r.row() to r.why())
        assertEquals(0, r.got.size, "nothing before the player plays")
        assertEquals(emptyList(), r.vizAsked.toList(), "no beats asked for before it plays")
        r.sim.conformancePosts(Arm.LEFT); r.sim.conformancePosts(Arm.RIGHT)
        r.play()
        r.until("four stretches") { r.pulses() >= 4 }
        assertEquals("main", r.onLoop { r.shell.currentWindowId() ?: "main" }, "Music was never opened")
        assertTrue(r.got.none { it.end } && r.got.all { it.image.size == 16 && it.depth == 20 }, "each alone: ${r.got.map { it.image.size }}")
        assertTrue(r.asked.none { "with ops" in it }, "a PULSE goes alone: ${r.asked}")
        val off = r.got.drop(1).map { g ->
            assertTrue(g.t0 <= 0, "a later stretch names an ended beat: ${g.t0}")
            val heard = r.onLoop { r.player.positionMs() - (r.clock() - g.at) } - 300 + g.t0 / 1.024
            abs(Math.floorMod(Math.round(heard) - 250 + 500, 1_000L) - 500)
        }.sorted()
        // beats a second apart: three in a row this near by chance is under one in fifty
        assertTrue(off[1] <= 40 && off.last() <= 120, "the named beats are the track's, where he hears them: $off ms off")
        val span = r.got[2].at - r.got[1].at
        assertTrue(span in 2_500..4_500, "a stretch is several seconds: $span ms")
        for (a in Arm.entries) {
            r.until("$a swelled and came back") { r.sim.pulseForTest(a).posts > 8 }
            val posts = r.sim.conformancePosts(a)
            assertTrue(posts.any { it > 55 } && 50 in posts && posts.all { it in 50..60 }, "$a: up to 20 % more, and back to 50: $posts")
        }
        assertEquals("Swell 20 %", r.row(), "a schedule runs: no reason")
        // a pause
        r.onLoop { r.player.pause() }
        r.until("the pause's count 0") { r.ends() == 1 }
        val n = r.got.size
        r.until("the row says it") { r.row() == "Swell 20 % (idle)" && r.why() == PulseChain.NOTHING_PLAYS }
        delay(700)
        assertEquals(n, r.got.size, "paused: one count 0, nothing after it")
        for (a in Arm.entries) assertEquals(50, r.sim.pulseForTest(a).lastPosted, "$a is back at its level")
        r.onLoop { r.player.play() }
        r.until("it goes on") { r.got.last().let { !it.end } }
        // a seek
        r.onLoop { r.player.seekTo(20_000) }
        r.until("the seek's count 0, then the new place's stretch") { r.ends() == 2 && !r.got.last().end }
        // the next track: its beats are asked for with Music not in front
        r.onLoop { r.player.next() }
        r.until("the next track's count 0, then its first stretch") { r.ends() >= 3 && !r.got.last().end && 2 in r.vizAsked }
        // the row off (a track's start moves its place: there may have been more than one stop by now)
        r.until("it has settled on the new track") { r.notes("pulse").last().startsWith("sent: ") && r.got.size == r.asked.count { it == "pulse" || it == "end" } }
        delay(600)
        val e = r.ends()
        r.shell.updateSettings { it.copy(pulse = PulseLook.OFF) }
        r.until("the row's count 0") { r.ends() == e + 1 && r.got.last().end }
        assertEquals("Off (default)", r.row())
        val m = r.got.size
        delay(700)
        assertEquals(m, r.got.size, "off: nothing after it")
        assertEquals(1, r.notes("pulse").count { it.startsWith("count 0: the row is off") }, "${r.notes("pulse")}")
        assertEquals(emptyList(), r.notes("fault").filter { "pulse" in it || "bind" in it })
    }

    /** §8.9, D84 items 8, 9: nothing while Brightness is `auto`, none of a swell at 100 (a dip goes), each said on the row;
     *  on the way to `auto` the count 0 is submitted BEFORE the brightness write. */
    @Test
    fun brightnessAutoAndFullSendNothingAndTheWayToAutoEndsItFirst_D84_9(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10, brightness = null)
        r.play(); delay(1_200)
        assertEquals(0, r.got.size, "auto: nothing")
        assertEquals("Swell 10 % (idle)" to PulseChain.AUTO, r.row() to r.why())
        assertEquals(emptyList(), r.vizAsked.toList(), "and no beats asked for")
        r.shell.updateSettings { it.copy(brightnessAuto = false, brightness = 100) }
        r.until("the row at 100") { r.why() == PulseChain.FULL }
        delay(400); assertEquals(0, r.got.size, "a swell at 100: nothing")
        r.shell.updateSettings { it.copy(pulse = PulseLook.DIP10) }
        r.until("a dip at 100 goes") { r.pulses() == 1 && r.got[0].depth == -10 }
        // 5 % is the byte 4: a dip of 10 % is less than one step (K5F, a-N1); 10 % shows one
        r.shell.updateSettings { it.copy(brightness = 5) }
        r.until("the row at 5 %") { r.row() == "Dip 10 % (idle)" && r.why() == PulseChain.LOW }
        val low = r.pulses()
        delay(400); assertEquals(low, r.pulses(), "too low to show: nothing")
        r.shell.updateSettings { it.copy(brightness = 10) }
        r.until("at 10 % it goes on") { r.pulses() > low }
        val (p, e) = r.pulses() to r.ends()
        r.asked.clear()
        r.shell.updateSettings { it.copy(brightnessAuto = true) }
        r.until("count 0") { r.ends() == e + 1 }
        assertEquals(listOf("end", "brightness auto"), r.asked.take(2), "the count 0 is submitted before the brightness write")
        delay(700)
        assertEquals(p, r.pulses(), "auto: nothing more")
    }

    /** §8.7, §8.9: below stage 7 no PULSE, and the row says why (a bit-13 build at stage 6); at stage 7 with the row Off and a
     *  song playing — his state right after arming — no message is asked for and no beats are loaded; a build without bit 13
     *  has no row. */
    @Test
    fun belowStage7AndWithTheRowOffNothingGoes_8_7(): Unit = virtualTest {
        for ((stage, look) in listOf(6 to PulseLook.DIP20, 7 to PulseLook.OFF)) {
            val r = Rig(stage)
            r.up(look)
            r.play(); delay(1_500)
            assertEquals(0, r.got.size, "stage $stage ${look.word}: nothing")
            assertTrue(r.asked.none { it == "pulse" || it == "end" }, "nor asked: ${r.asked}")
            assertEquals(emptyList(), r.vizAsked.toList(), "no beats loaded")
            assertEquals(if (stage == 6) "Dip 20 % (idle)" to PulseChain.NO_STAGE else "Off (default)" to "", r.row() to r.why())
            assertEquals(if (stage == 6) listOf("nothing sent: ${PulseChain.NO_STAGE}") else emptyList(), r.notes("pulse"), "said once, or nothing to say")
        }
        assertEquals(null, Rig(7, 0x1dff).also { it.up(PulseLook.DIP20) }.row(), "no bit 13: no row")
    }

    /** Decisions D122 item 3 (D84 item 12 amended): a rest sends nothing for a running Pulse — the lease's release clears it
     *  on both lenses — and nothing is sent while the shell sleeps, a way to `auto` before the release has landed included;
     *  the wake's session goes on with a new stretch only once it is up (§8.11). */
    @Test
    fun aRestSendsNothingForItAndTheLeaseClearsIt_D122_3(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs, and both lenses have swelled") { r.pulses() >= 1 && Arm.entries.all { r.sim.pulseForTest(it).posts > 0 } }
        r.asked.clear()
        r.t.leaseGate = kotlinx.coroutines.CompletableDeferred()
        assertTrue(r.shell.devProbe("rest", "on"))
        r.until("asleep, the release on its way") { r.shell.glassesAsleep && "lease false" in r.asked && r.t.state.value.leaseHeld }
        r.shell.updateSettings { it.copy(brightnessAuto = true) }
        r.until("Brightness is auto") { "brightness auto" in r.asked }
        r.shell.updateSettings { it.copy(brightnessAuto = false, brightness = 60) }
        r.t.leaseGate!!.complete(Unit)
        r.until("the release clears it on both lenses") { Arm.entries.none { r.sim.pulseForTest(it).scheduled } && !r.t.state.value.leaseHeld }
        r.t.leaseGate = null
        val n = r.pulses()
        r.onLoop { r.player.seekTo(9_000) }
        delay(4_600)
        for (a in Arm.entries) assertEquals(50, r.sim.pulseForTest(a).lastPosted, "$a is back at its level")
        assertTrue(n == r.pulses() && r.ends() == 0 && r.asked.none { it == "pulse" || it == "end" }, "asleep: nothing asked for longer than a stretch: ${r.asked}")
        assertTrue(r.shell.devProbe("rest", "off"))
        r.until("awake", 40_000) { r.t.state.value.let { it.started && it.leaseHeld } && !r.shell.glassesAsleep }
        r.onLoop { r.player.play() }            // the rig's player is on no record: a session start restores it stopped
        r.until("it goes on", 40_000) { r.pulses() > n }
        assertEquals(0, r.ends(), "no count 0 into the wake's session: ${r.notes("pulse")}")
        assertEquals(emptyList(), r.notes("fault").filter { "pulse: " in it }, "no gate fault")
    }

    /** §36, decisions D122 item 3: at the firmware's Silent Mode push with a stretch running no image is submitted after it
     *  — the glasses refuse every one. */
    @Test
    fun theSilentModePushIsAnsweredWithNoImage_36(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.settingsInFront()
        r.until("it runs") { r.pulses() >= 1 }
        r.asked.clear(); r.t.flushes.clear()
        r.sim.setSilent(true)
        r.until("asleep") { r.shell.glassesAsleep && !r.t.state.value.leaseHeld }
        delay(700)
        assertEquals(listOf("lease false"), r.asked.toList())
        assertEquals(emptyList(), r.t.flushes.filter { it == "end" || it == "pulse" }, "no Pulse message after the push")
        assertEquals(emptyList(), r.t.flushes.dropWhile { it != "lease false" }.drop(1), "nothing after the sleep")
        assertTrue(r.notes("pulse").none { "count 0" in it }, "${r.notes("pulse")}")
    }

    /** Decisions D122 item 2: a stretch that comes due is never sent beside a flush — not in the pump that submits a frame,
     *  not while one is in flight (the slot kept for a gesture, §32) — and goes at the pump that finds the link idle. */
    @Test
    fun aNewStretchGoesOnlyIntoAnIdleLink_D122_2(): Unit = virtualTest {
        val r = Rig(7, paced = true)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 && r.shell.isQuiescent() }
        r.shell.pumpHeldForTest = true
        delay(4_400)                                        // its next stretch is due, and no pump has been
        r.t.flushes.clear(); r.t.holdAcks = true
        r.onLoop { r.shell.pumpHeldForTest = false; r.shell.services.openWindow("settings", null) }      // a gesture's frame and the stretch in one pump
        r.until("the frame went out") { r.t.flushes.isNotEmpty() }
        repeat(5) { delay(60); r.onLoop {} }                // pumps with it in flight
        assertTrue(r.t.flushes.none { it != "frame" }, "the frame alone, and nothing behind it: ${r.t.flushes}")
        r.t.letAcksGo()
        r.until("the stretch, by the pump of the answer that left the link idle — the idle tick's 5 s would be late by a stretch", 1_500) { "pulse" in r.t.flushes }
        assertTrue(r.notes("pulse").any { "after it was due (the link was busy)" in it }, "${r.notes("pulse")}")
    }

    /** K5G (pass 2's finding 1): a staging run — here Main's, in pieces — submits each piece in the pump that finds the link idle.
     *  A stretch that is due goes out ahead of the next piece, not after the run; the piece follows it. */
    @Test
    fun aDueStretchGoesBeforeTheNextPieceOfAStagingRun_D132(): Unit = virtualTest {
        val r = Rig(7, paced = true)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 && r.shell.isQuiescent() }
        r.shell.updateSettings { it.copy(cachedText = "off") }
        r.until("pixels, at rest") { !r.shell.cachedTextActive && r.shell.isQuiescent() && r.t.state.value.inFlight == 0 }
        r.t.holdFrom = { f -> f.label == "STAGE" && f.ops.sumOf { (it as wm.damage.core.transport.DisplayOp.CacheWrite2).payload.size } >= 3_000 }
        r.shell.updateSettings { it.copy(cachedText = "on") }       // everything staged goes again
        r.vt.until(30_000, { "the run's first piece in flight: ${r.t.labels.takeLast(8)} ${r.notes("stage").takeLast(4)} ${r.notes("mainstage").takeLast(4)}" }) { r.t.holdAcks && r.t.state.value.inFlight >= 1 }
        delay(4_400)                                        // a stretch is over within 4 s: the next one is due, and waits for the piece
        assertTrue(r.t.labels.takeLastWhile { it != "STAGE" }.none { it == "PULSE" }, "no stretch behind the piece: ${r.t.labels.takeLast(6)}")
        val piece = r.notes("stage").last { "submitted as flush" in it }
        assertTrue(Regex("piece 1 of (\\d+)").find(piece).let { it != null && it.groupValues[1].toInt() > 1 }, "more than one piece: ${r.notes("stage").takeLast(6)}")
        r.t.labels.clear()
        r.t.letAcksGoInTurn()                               // the idle tick's chrome may be in flight behind the piece
        r.until("the next piece and the stretch") { "STAGE" in r.t.labels && "PULSE" in r.t.labels }
        assertEquals(listOf("PULSE", "STAGE"), r.t.labels.filter { it == "PULSE" || it == "STAGE" }.take(2), "the stretch, then the run's next piece: ${r.t.labels}")
    }

    /** A submit that throws (a session ending under the pump) is tried again by the next pump something else causes, never by
     *  one of its own (K5F, a-F3 / b-1); nothing is said to be sent before its submit; afterwards the beats go on. */
    @Test
    fun aSubmitThatThrowsAsksForNoPump_D122_1(): Unit = runBlocking {   // real time: it bounds a loop of pumps a defect could make spin, which the stepped clock does not end
        val r = Rig(7, paced = true)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.t.pulseThrows = true
        r.until("a submit threw") { r.t.tries.isNotEmpty() }
        delay(400)
        r.t.pulseThrows = false
        delay(50)
        val tries = r.t.tries.toList()
        println("K5F: a submit that throws was tried at ${tries.map { it - tries[0] }} ms")
        assertTrue(tries.size <= 12, "other messages pump (here one about every 100 ms); its own would be hundreds in 400 ms: ${tries.size}")
        assertEquals(tries.size, r.notes("pulse").count { it.startsWith("not sent: ") }, "each said")
        val n = r.pulses()
        r.until("it goes on") { r.pulses() > n }
        r.until("every message said to be sent was") { r.notes("pulse").count { it.startsWith("sent: ") } == r.pulses() }
    }

    /** The chain asks for its own pump when its next stretch is due (envelope item 2): on the product's pacing nothing else
     *  pumps in time, over beats as the analyser writes them. The figure printed is the link's bytes, measured here. */
    @Test
    fun eachStretchStartsByTheChainsOwnPump_8_9(): Unit = virtualTest {
        val r = Rig(7, paced = true, viz = analysed())
        val bytes = java.util.concurrent.atomic.AtomicInteger()
        r.t.onWrite = { a, p -> if (a == Arm.LEFT && PULSE_16 in p.joinToString("") { "%02x".format(it) }) bytes.addAndGet(p.size); p }
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("six stretches", 60_000) { r.pulses() >= 6 }
        val gaps = r.got.zipWithNext { a, b -> b.at - a.at }
        val ms = r.got[5].at - r.got[0].at
        println("K5F: ${r.got.size} PULSEs on beats ±1 analyser frame at 120 a minute, $gaps ms apart; ${"%.0f".format(bytes.get() / r.got.size.toDouble())} B each written to LEFT: " +
            "${"%.1f".format(bytes.get() / r.got.size * 5 * 1000.0 / ms)} B/s (measured on the simulator)")
        assertTrue(gaps.drop(1).all { it < 4_500 }, "the next stretch starts as the last one ends, not at the idle tick's 5 s: $gaps")
    }

    /** §8.11: a session that ends mid-stretch while the shell is awake. The new one starts with nothing running — no count 0
     *  into it, though the song stopped in between — and an answer of the old session is no answer of this one's: nothing
     *  is said of it and it moves no streak. The beats go on with the song. */
    @Test
    fun aNewSessionForgetsTheOldOnesSchedule_8_11(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.t.swallow = true                                  // the next stretch is taken and not answered in this session
        r.until("one unanswered") { r.t.swallowed.size == 1 }
        r.t.swallow = false
        val n = r.got.size
        r.asked.clear()
        assertTrue(r.t.restartSession("test: a restart while awake"))
        r.until("the new session is up", 40_000) { r.t.connects == 2 && r.t.state.value.let { it.started && it.pulse } && r.shell.isQuiescent() }
        delay(700)
        assertTrue(r.player.state.play != PlayState.PLAYING, "the rig's player is on no record: a start restores it stopped")
        assertTrue(n == r.got.size && r.asked.none { it == "end" || it == "pulse" }, "nothing into the new session: ${r.asked} ${r.notes("pulse").takeLast(4)}")
        r.onLoop { r.player.play() }
        r.until("it goes on, though a flush of the old session was never answered") { r.pulses() > n }
        r.t.late(r.t.swallowed.single())
        delay(300); r.onLoop {}
        assertEquals(emptyList(), r.notes("pulse").filter { it.startsWith("the PULSE failed") }, "the old session's answer is not judged")
    }

    /** D84 item 4: only Damage's own player — Spotify's session in front (its own track stays in hand), nothing is sent. */
    @Test
    fun anotherAppsPlayerSendsNothing_D84_4(): Unit = virtualTest {
        val r = Rig(7, spotify = "His Song")
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.player.spotifyFrom = r.clock()                    // its place moves, as the phone's does: a standing one is the stall's
        r.onLoop { r.player.setBackend(wm.damage.core.windows.music.Backend.SPOTIFY); r.player.pretendSpotifySession(true) }
        r.until("Spotify plays and the count 0 went") { r.player.state.let { it.backend == wm.damage.core.windows.music.Backend.SPOTIFY && it.play == PlayState.PLAYING } && r.ends() >= 1 }
        delay(300)
        val n = r.got.size
        delay(1_500)
        assertEquals(n, r.got.size, "nothing while Spotify plays: ${r.notes("pulse").takeLast(4)}")
        assertEquals("Swell 10 % (idle)" to PulseChain.NOTHING_PLAYS, r.row() to r.why())
    }

    /** The player plays and its place stands (the stream waits for data): no place to name a beat by. One count 0, then
     *  nothing while it stands; the beats go on once the place moves. */
    @Test
    fun aStalledPlayerIsOneCount0UntilThePlaceMoves_8_9(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.player.pcStopsServing()
        r.until("the stall's count 0") { r.ends() >= 1 }
        delay(800)
        val (k, e) = r.pulses() to r.ends()
        delay(4_600)
        assertEquals(PlayState.PLAYING, r.player.state.play, "the song still plays")
        assertEquals(k to e, r.pulses() to r.ends(), "nothing while the place stands, for longer than a stretch: ${r.notes("pulse").takeLast(6)}")
        assertTrue(e <= 2, "one count 0, and one more at most where a stretch went out before the place was known to stand: $e")
        assertEquals("Swell 10 % (idle)" to PulseChain.NOTHING_PLAYS, r.row() to r.why())
        r.player.pcServes = true
        r.until("it goes on") { r.pulses() > k }
    }

    /** §36 with a PULSE: the glasses refuse it and no push said why — the refused messages count in the streak that puts the
     *  shell to sleep, each failure is in the journal, an accepted one ends the streak, and nothing is sent
     *  asleep. */
    @Test
    fun refusedPulsesPutTheShellToSleepAndAreSaid_36(): Unit = virtualTest {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.settingsInFront()                           // nothing of the player's on the glass: no content between the PULSEs, or a frame ends the streak
        r.sim.reportSilentRestored = false            // nothing the glasses send says Silent Mode
        // an accepted one between refused ones starts the streak again: two refused, two taken, two refused — awake
        for (refused in listOf(true, false, true)) {
            r.t.refusePulses = refused; val (n, p) = r.asked.size to r.notes("pulse").count { "not sent again" in it }
            r.onLoop { r.player.seekTo(if (refused) 8_000 else 14_000) }
            r.until("a seek's count 0 and stretch, answered") { r.asked.size >= n + 2 && r.notes("pulse").count { "not sent again" in it } == p + (if (refused) 2 else 0) }
            delay(80)
        }
        assertTrue(!r.shell.glassesAsleep, "two in a row is not three: ${r.notes("pulse")}")
        r.t.refusePulses = false; val e = r.ends()
        r.onLoop { r.player.seekTo(20_000) }
        r.until("one taken") { r.ends() > e && r.t.state.value.inFlight == 0 && r.asked.last() == "pulse" }
        delay(80); r.t.refusePulses = true; r.asked.clear()
        // a seek is a count 0 and a stretch: the second seek's count 0 is the third in a row (a frame accepted in between starts it again)
        for (k in 1..8) { if (r.shell.glassesAsleep) break; r.onLoop { r.player.seekTo(20_000L + 3_000 * (k % 2)) }; delay(400) }
        r.until("asleep by the streak") { r.notes("silent").any { "refused 3 frames in a row" in it } }
        assertTrue(r.notes("pulse").count { "failed (" in it && "not sent again" in it } >= 3, "each said: ${r.notes("pulse")}")
        r.until("the lease goes") { "lease false" in r.asked }
        assertEquals("lease false", r.asked.last(), "${r.asked}")
        val k = r.asked.count { it == "pulse" }
        delay(4_600)
        assertEquals(k, r.asked.count { it == "pulse" }, "nothing asleep: ${r.asked}")
    }
}
