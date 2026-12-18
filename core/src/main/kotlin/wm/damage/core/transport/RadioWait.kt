package wm.damage.core.transport

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.selects.select

/**
 * One arm's waits on its radio requests: each ends on the request's answer OR on the arm's link being reported down,
 * whichever comes first — an event, never a time bound.
 *
 * Why the report as well: the phone's BLE library (Nordic Android-BLE-Library 2.7.5, read in its bytecode:
 * `BleManagerHandler$4.onConnectionStateChange` and `BleManagerHandler.close`) answers the request IN PROGRESS when a
 * link ends, but clears the requests QUEUED behind it without answering any of them. A request asked while another
 * was in progress, on a link that then drops by itself, is never answered, and a wait on its answer alone never
 * returns (a disconnect at a stop, or a lane's write that a stop's lease release waits behind).
 *
 * The arm's observer calls [linkDown] for every report it has: a disconnect of any reason, in use or not, and a
 * connect attempt that failed. The "already down" read is made once, AFTER the wait is registered: the library sets
 * its own state before it posts the report, so a report that came before the registration shows in that state, and
 * one after it ends the registered wait — none falls between the read and the ask. Nothing is kept between waits: a
 * report with no wait in progress ends nothing later.
 *
 * Each ask has its own answer: one that comes late, after its wait has ended, completes a deferred nobody waits on —
 * it ends no later wait and touches no later link.
 *
 * What does NOT end a wait: the library also clears its queue while the link stays up, with no answer to the queued
 * requests and no link-down report, in three places, each beside `onServicesInvalidated()`
 * (`BleManagerHandler$4.onServiceChanged` @45; `BleManagerHandler$4.onCharacteristicChanged` on the Service Changed
 * characteristic, API 30 and below, @64; `BleManagerHandler.lambda$nextRequest$147` @47, after a device-cache refresh,
 * which this app never asks for), so a request queued at that moment leaves its wait open; a service change on an up
 * link has not been seen in his phone's logs.
 */
class RadioWait {
    enum class End {
        /** The request's answer came (a failure is thrown instead). */
        ANSWERED,
        /** The arm's link was reported down first; the request may still sit in the library, unanswered. */
        LINK_DOWN,
        /** The link was down already: nothing was asked. */
        NOT_ASKED,
    }

    private val waits = HashSet<CompletableDeferred<Unit>>()

    /** The arm's link was reported down: every wait in progress ends. */
    fun linkDown() {
        val now = synchronized(waits) { waits.toList().also { waits.clear() } }
        for (w in now) w.complete(Unit)
    }

    /** The waits in progress: a wait leaves the set when it ends, however it ends. */
    internal val pending: Int get() = synchronized(waits) { waits.size }

    /**
     * Ask with [send] unless [isDown] says the arm's link is down already, then wait for the answer [send]'s request
     * completes, or for [linkDown]. [send] only enqueues: the library's callbacks complete the answer (a failure
     * completes it exceptionally, and that failure is thrown here).
     */
    suspend fun ask(isDown: () -> Boolean, send: (answer: CompletableDeferred<Unit>) -> Unit): End {
        val down = CompletableDeferred<Unit>()
        synchronized(waits) { waits.add(down) }
        try {
            if (isDown()) return End.NOT_ASKED
            val answer = CompletableDeferred<Unit>()
            send(answer)
            return select {
                answer.onAwait { End.ANSWERED }
                down.onAwait { End.LINK_DOWN }
            }
        } finally {
            synchronized(waits) { waits.remove(down) }
        }
    }
}
