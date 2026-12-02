package wm.damage.core

import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import wm.damage.core.motion.Motion
import wm.damage.core.shell.Persistence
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
 * [MusicLaneShellTest.Lib] (three tracks written here, no file, no database), the beats are [VizData] written in the test
 * ([beats]), and the link is [StartRig] over [GlassFirmwareSim]: nothing is contacted.
 */
class PulseShellTest {
    private val rigs = ArrayList<Rig>()
    @AfterTest fun clean() { for (r in rigs) { runBlocking { r.keeper.stop() }; r.scope.cancel(); r.tmp.toFile().deleteRecursively() } }

    private fun beats(everyMs: Int, n: Int = 70, from: Int = 250) = VizData(1, 0, 0, ByteArray(0), 0, ByteArray(0), IntArray(n) { from + it * everyMs })

    private companion object { /** The image message's data field holding a 16-byte mode 26 sub 9. */ const val PULSE_16 = "42101a09" }

    /** What the shell asked of the transport, in order: a PULSE, a count 0, a brightness write, the lease let go. */
    private class Link(sim: GlassFirmwareSim, scope: CoroutineScope, file: java.nio.file.Path, val asked: CopyOnWriteArrayList<String>) :
        StartRig(sim, scope, clock = System::currentTimeMillis, c1StageFile = file) {
        override suspend fun submit(flush: FlushRequest): Long {
            if (flush.tail.any { CfwModes.carriesPulse(it) })
                asked += (if (flush.tail.single().contentEquals(Motion.pulseEnd())) "end" else "pulse") + (if (flush.ops.isEmpty()) "" else " with ops")
            return super.submit(flush)
        }
        /** The glasses answer every PULSE as their Silent Mode answers every frame (§36: the image ack's status 5), and
         *  nothing else so. The model handles the write inside the call, so the next image ack is this one's. */
        @Volatile var refusePulses = false
        private val ackOfPulse = java.util.concurrent.atomic.AtomicBoolean()
        override suspend fun writeArm(arm: Arm, packet: ByteArray) {
            if (refusePulses && arm == Arm.LEFT && PULSE_16 in packet.joinToString("") { "%02x".format(it) }) ackOfPulse.set(true)
            super.writeArm(arm, packet)
        }
        init {
            onNotify = { _, p ->
                val f = AaFrame.Reassembler {}.offer(p)
                if (f == null || f.sid != EvenHubMsg.SID || !f.payload.copyOf(2).contentEquals(Pb.v(1, EvenHubMsg.CMD_IMAGE + 1)) || !ackOfPulse.compareAndSet(true, false)) p
                else {
                    val body = f.payload.copyOf()
                    check(body[body.size - 2].toInt() == 8 shl 3) { "the image ack ends in its status (field 8)" }
                    body[body.size - 1] = 5
                    AaFrame.frame(f.seq, EvenHubMsg.SID, EvenHubMsg.FLAG_ACK, body, AaFrame.TYPE_RESPONSE).single()
                }
            }
        }
        override fun setBrightness(auto: Boolean, level: Int) { asked += "brightness ${if (auto) "auto" else level}"; super.setBrightness(auto, level) }
        override suspend fun setLeaseWanted(wanted: Boolean) { asked += "lease $wanted"; super.setLeaseWanted(wanted) }
    }

    private class Got(val at: Long, val image: ByteArray) {
        val end get() = image.contentEquals(Motion.pulseEnd())
        val t0 get() = (0 until 4).fold(0) { a, k -> a or ((image[2 + k].toInt() and 0xFF) shl (8 * k)) }
        val depth get() = image[12].toInt()
    }

    private inner class Rig(stage: Int, features: Int = 0x3dff) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val tmp = Files.createTempDirectory("damage-pulse")
        val clock: () -> Long = { System.currentTimeMillis() }
        val sim = GlassFirmwareSim().also { it.damageContract = 2; it.damageFeatures = features; it.conformanceBrightness(50) }
        val asked = CopyOnWriteArrayList<String>()
        val t = Link(sim, scope, tmp.resolve("c1-stage").also { f -> Files.writeString(f, LadderRecord(stage = stage, sessionKib = 256).encode()) }, asked)
        val journal = tmp.resolve("journal.jsonl")
        val ct = wm.damage.core.comp.CachedText(FakeText())
        val shell = Shell(ct, t, Persistence(tmp.resolve("state.json")), journal, scope) { Shell.LocalClock(12, 0, "12:00", "PM") }
        val keeper = wm.damage.core.shell.ShellKeeper(shell, t, scope, retryPauseMs = 100)
        val lib = MusicLaneShellTest.Lib()
        val vizAsked = CopyOnWriteArrayList<Int>()
        val player = SimMusicPlayer(lib, clock)
        val win = MusicWindow(ct, lib, player, scope, clock = clock)
        /** Every image on LEFT that carries a PULSE, whole, with the time it was handled. */
        val got = CopyOnWriteArrayList<Got>()

        init {
            rigs += this
            sim.imageObserver = { arm, img -> if (arm == Arm.LEFT && CfwModes.carriesPulse(img)) got += Got(clock(), img.copyOf()) }
            shell.register(win)
            lib.vizFor = { id -> vizAsked += id; beats(500) }
            t.devProbe("c1", "$stage")
            scope.launch { while (true) { synchronized(sim) { val now = clock(); for (a in Arm.entries) sim.conformanceWake(a, now) }; delay(4) } }
        }
        fun notes(kind: String): List<String> = if (!Files.exists(journal)) emptyList() else Files.readAllLines(journal)
            .filter { "\"ev\":\"note\",\"kind\":\"$kind\"" in it }.map { it.substringAfter("\"detail\":\"").substringBefore("\"") }
        fun <T> onLoop(block: () -> T): T {
            val out = java.util.concurrent.CompletableFuture<T>()
            shell.services.runOnShell { out.complete(block()) }
            return out.get(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        suspend fun until(what: String, maxMs: Long = 30_000, cond: () -> Boolean) =
            waitUntil(maxMs, 5, { "$what — asked $asked; pulse ${notes("pulse").takeLast(6)}; faults ${notes("fault").takeLast(4)}" }, cond)
        fun pulses() = got.count { !it.end }
        fun ends() = got.count { it.end }
        fun row() = onLoop { shell.settingsWindowForTest().rowsForTest("Global").firstOrNull { it.first == "Pulse" }?.second }
        suspend fun up(look: PulseLook, brightness: Int? = 60) {
            keeper.start(); until("start") { t.state.value.started && shell.isQuiescent() }
            shell.updateSettings { it.copy(cachedText = "on", pulse = look, brightnessAuto = brightness == null, brightness = brightness ?: 60) }
            until("the atlas goes live") { shell.cachedTextActive && shell.cachedFontsLive.isNotEmpty() }
        }
        suspend fun play() { onLoop { player.playQueue(lib.tracks.map { it.ref() }, 0, Mode.QUEUE, "test") }; until("playing") { player.state.play == PlayState.PLAYING } }
    }

    /** §8.9, D84 items 4, 7, 8, 10: at stage 7 with the row on, Main in front and Music never opened, the beats of what
     *  Damage's own player plays go out — each PULSE alone (16 B, its own image), a stretch at most every few seconds, its
     *  t0 ≤ 0, on the track's beats; both lenses post the swell and return to their level. A pause, a seek, the next track
     *  and the row off each end it with one count 0. The figure printed is the link's bytes for it, measured here. */
    @Test
    fun theBeatsGoOutWhicheverWindowIsInFrontAndEachStopEndsThem_8_9(): Unit = runBlocking {
        val r = Rig(7)
        val bytes = java.util.concurrent.atomic.AtomicInteger()
        r.t.onWrite = { a, p -> if (a == Arm.LEFT && PULSE_16 in p.joinToString("") { "%02x".format(it) }) bytes.addAndGet(p.size); p }
        r.up(PulseLook.SWELL20)
        assertTrue(r.t.state.value.pulse, "stage 7: ${r.notes("keeper")}")
        assertEquals("Swell 20 % · ${PulseChain.NOTHING_PLAYS}", r.row())
        assertEquals(0, r.got.size, "nothing before the player plays")
        assertEquals(emptyList(), r.vizAsked.toList(), "no beats asked for before it plays")
        r.sim.conformancePosts(Arm.LEFT); r.sim.conformancePosts(Arm.RIGHT)
        r.play()
        val t0 = System.currentTimeMillis()
        r.until("three stretches") { r.pulses() >= 3 }
        val ms = System.currentTimeMillis() - t0
        assertEquals("main", r.onLoop { r.shell.currentWindowId() ?: "main" }, "Music was never opened")
        assertTrue(r.got.none { it.end } && r.got.all { it.image.size == 16 && it.depth == 20 }, "each alone: ${r.got.map { it.image.size }}")
        assertTrue(r.asked.none { "with ops" in it }, "a PULSE goes alone: ${r.asked}")
        for (g in r.got.drop(1)) {
            assertTrue(g.t0 <= 0, "a later stretch names an ended beat: ${g.t0}")
            val place = r.onLoop { r.player.positionMs() - (System.currentTimeMillis() - g.at) } + g.t0 / 1.024
            val off = Math.floorMod(Math.round(place) - 250 + 250, 500L) - 250
            assertTrue(abs(off) <= 120, "the named beat is one of the track's: $off ms off")
        }
        val span = r.got[2].at - r.got[1].at
        assertTrue(span in 2_500..4_500, "a stretch is several seconds: $span ms")
        println("K5: ${r.pulses()} PULSEs in $ms ms, ${bytes.get()} B written to LEFT for them: ${"%.1f".format(bytes.get() * 1000.0 / ms)} B/s on the link (measured on the simulator at 120 beats a minute)")
        for (a in Arm.entries) {
            r.until("$a swelled and came back") { r.sim.pulseForTest(a).posts > 8 }
            val posts = r.sim.conformancePosts(a)
            assertTrue(posts.any { it > 55 } && posts.all { it in 50..60 }, "$a: 50 and up to 20 % more: $posts")
        }
        assertEquals("Swell 20 %", r.row(), "a schedule runs: no reason")
        // a pause
        r.onLoop { r.player.pause() }
        r.until("the pause's count 0") { r.ends() == 1 }
        val n = r.got.size
        r.until("the row says it") { r.row() == "Swell 20 % · ${PulseChain.NOTHING_PLAYS}" }
        delay(700)
        assertEquals(n, r.got.size, "paused: one count 0, nothing after it")
        assertTrue(r.sim.conformancePosts(Arm.LEFT).lastOrNull() in listOf(null, 50), "back at its level")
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
    fun brightnessAutoAndFullSendNothingAndTheWayToAutoEndsItFirst_D84_9(): Unit = runBlocking {
        val r = Rig(7)
        r.up(PulseLook.SWELL10, brightness = null)
        r.play(); delay(1_200)
        assertEquals(0, r.got.size, "auto: nothing")
        assertEquals("Swell 10 % · ${PulseChain.AUTO}", r.row())
        assertEquals(emptyList(), r.vizAsked.toList(), "and no beats asked for")
        r.shell.updateSettings { it.copy(brightnessAuto = false, brightness = 100) }
        r.until("the row at 100") { r.row() == "Swell 10 % · ${PulseChain.FULL}" }
        delay(400); assertEquals(0, r.got.size, "a swell at 100: nothing")
        r.shell.updateSettings { it.copy(pulse = PulseLook.DIP10) }
        r.until("a dip at 100 goes") { r.pulses() == 1 && r.got[0].depth == -10 }
        r.asked.clear()
        r.shell.updateSettings { it.copy(brightnessAuto = true) }
        r.until("count 0") { r.ends() == 1 }
        assertEquals(listOf("end", "brightness auto"), r.asked.take(2), "the count 0 is submitted before the brightness write")
        delay(700)
        assertEquals(1, r.pulses(), "auto: nothing more")
    }

    /** §8.7, §8.9: below stage 7 no PULSE, and the row says why (a bit-13 build at stage 6); a build without bit 13 has no
     *  row and sends none at a stored 7. */
    @Test
    fun belowStage7NothingGoesAndTheRowSaysWhy_8_7(): Unit = runBlocking {
        for ((stage, features) in listOf(6 to 0x3dff, 7 to 0x1dff)) {
            val r = Rig(stage, features)
            r.up(PulseLook.DIP20)
            r.play(); delay(1_500)
            assertEquals(0, r.got.size, "stage $stage 0x${features.toString(16)}: nothing")
            assertTrue(r.asked.none { it == "pulse" || it == "end" }, "nor asked: ${r.asked}")
            assertEquals(if (features == 0x3dff) "Dip 20 % · ${PulseChain.NO_STAGE}" else null, r.row())
            assertEquals(1, r.notes("pulse").count { it == "nothing sent: ${PulseChain.NO_STAGE}" }, "said once: ${r.notes("pulse")}")
        }
    }

    /** D84 item 12: a rest ends a running Pulse first — the count 0 is submitted before the lease is let go — and nothing is
     *  sent while the shell sleeps; the wake's session goes on with a new stretch only once it is up (§8.11). */
    @Test
    fun aRestEndsItFirstAndNothingIsSentAsleep_D84_12(): Unit = runBlocking {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.asked.clear()
        assertTrue(r.shell.devProbe("rest", "on"))
        r.until("asleep") { "lease false" in r.asked }
        assertEquals(listOf("end", "lease false"), r.asked.toList(), "the count 0 first")
        val n = r.got.count { !it.end }
        r.onLoop { r.player.seekTo(9_000) }
        delay(4_600)
        assertEquals(n, r.pulses(), "asleep: no PULSE for longer than a stretch")
        assertEquals(1, r.asked.count { it == "end" }, "one count 0: ${r.asked}")
        assertTrue(r.shell.devProbe("rest", "off"))
        r.until("awake, and it goes on", 40_000) { r.pulses() > n }
        assertEquals(emptyList(), r.notes("fault").filter { "pulse: " in it }, "no gate fault")
    }

    /** The player plays and its place stands (the stream waits for data): no place to name a beat by. One count 0, then
     *  nothing while it stands; the beats go on once the place moves. */
    @Test
    fun aStalledPlayerIsOneCount0UntilThePlaceMoves_8_9(): Unit = runBlocking {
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
        assertEquals("Swell 10 % · ${PulseChain.NOTHING_PLAYS}", r.row())
        r.player.pcServes = true
        r.until("it goes on") { r.pulses() > k }
    }

    /** §36 with a PULSE: the glasses refuse it and no push said why — the refused messages count in the streak that puts the
     *  shell to sleep, each failure is in the journal, no count 0 is asked after a refusal and nothing is sent
     *  asleep. */
    @Test
    fun refusedPulsesPutTheShellToSleepAndAreSaid_36(): Unit = runBlocking {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.onLoop { r.shell.services.openWindow("settings", null) }            // nothing of the player's on the glass: no content between the PULSEs
        r.sim.reportSilentRestored = false            // nothing the glasses send says Silent Mode
        r.t.refusePulses = true; r.asked.clear()
        r.until("asleep by the streak", 40_000) { r.notes("silent").any { "refused 3 frames in a row" in it } }
        assertTrue(r.notes("pulse").count { it.startsWith("the PULSE failed (") && "not sent again" in it } >= 3, "said: ${r.notes("pulse")}")
        assertTrue("end" !in r.asked && r.asked.last() == "lease false", "each refused one was a stretch of its own, and no count 0 after a refusal: ${r.asked}")
        val k = r.asked.count { it == "pulse" }
        delay(4_600)
        assertEquals(k, r.asked.count { it == "pulse" }, "nothing asleep")
    }

    /** §8.6, §8.9: a refusal RIGHT reports — it names no slot and no tag — is in the journal as the PULSE's. */
    @Test
    fun aRefusedPulseIsSaidAsOne_8_9(): Unit = runBlocking {
        val r = Rig(7)
        r.up(PulseLook.SWELL10)
        r.play()
        r.until("it runs") { r.pulses() >= 1 }
        r.t.devProbe("selftest", "live:" + Motion.pulse(0, 130_000L, 4, 10, 32, 192).also { it[12] = 0 }.joinToString("") { "%02x".format(it) })     // depth 0: refused 12
        r.until("said") { r.notes("pulse").any { it.startsWith("RIGHT refused a mode-26 message without a slot — the PULSE") } }
        r.until("and it goes on") { r.pulses() >= 3 }
    }
}
