package wm.damage.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import wm.damage.core.transport.RadioWait

/** A wait on one arm's radio request ends on the request's answer or on the arm's link-down report, whichever comes
 *  first; an arm whose link is down is not asked; a report is not lost between the read of the link's state and the
 *  ask; an answer that comes late reaches no later wait; a wait that has ended is no longer held. The phone's library clears a request queued behind another
 *  one without answering it when the link ends (`RadioWait`): the request that is never answered below is that one. */
class RadioWaitTest {

    @Test
    fun aRequestThatIsNeverAnsweredEndsOnTheLinkDownReport() = virtualTest {
        val vt = RigTime.current()
        val w = RadioWait()
        var asked = 0
        var first: CompletableDeferred<Unit>? = null
        val wait = async { w.ask({ false }) { a -> asked++; first = a } }
        vt.until(1_000, { "the request was not asked" }) { asked == 1 }
        delay(50)
        assertTrue(!wait.isCompleted, "nothing but the report may end this wait")
        w.linkDown()
        vt.until(1_000, { "the link-down report did not end a wait on a request that is never answered" }) { wait.isCompleted }
        assertEquals(RadioWait.End.LINK_DOWN, wait.await())
        assertEquals(0, w.pending, "a wait that ended on the report is still held")

        // the abandoned request's answer, arriving now, reaches no later wait (a new link's)
        val next = async { w.ask({ false }) { _ -> asked++ } }
        vt.until(1_000, { "the second request was not asked" }) { asked == 2 }
        first!!.complete(Unit)
        delay(50)
        assertTrue(!next.isCompleted, "a late answer of the earlier request ended a later wait")
        w.linkDown()
        vt.until(1_000, { "the second wait did not end on its report" }) { next.isCompleted }
        assertEquals(RadioWait.End.LINK_DOWN, next.await())
    }

    @Test
    fun aRequestThatIsAnsweredEndsOnItsAnswer() = virtualTest {
        val vt = RigTime.current()
        val w = RadioWait()
        w.linkDown()            // a report with no wait in progress is kept for none
        val atOnce = async { w.ask({ false }) { a -> a.complete(Unit) } }
        vt.until(1_000, { "an answer given at once did not end the wait" }) { atOnce.isCompleted }
        assertEquals(RadioWait.End.ANSWERED, atOnce.await())

        var answer: CompletableDeferred<Unit>? = null
        val wait = async { w.ask({ false }) { a -> answer = a } }
        vt.until(1_000, { "the request was not asked" }) { answer != null }
        delay(50)
        assertTrue(!wait.isCompleted, "the wait ended before the answer")
        answer!!.complete(Unit)
        vt.until(1_000, { "the answer did not end the wait (no report came)" }) { wait.isCompleted }
        assertEquals(RadioWait.End.ANSWERED, wait.await())
        assertEquals(0, w.pending, "a wait that ended on its answer is still held (one would be kept a packet until the arm's next link end)")

        val failed = async { runCatching { w.ask({ false }) { a -> a.completeExceptionally(IllegalStateException("status 133")) } } }
        vt.until(1_000, { "a failed answer did not end the wait" }) { failed.isCompleted }
        val e = failed.await().exceptionOrNull()
        assertTrue(e is IllegalStateException && e.message == "status 133", "a failed answer is thrown as itself: $e")
    }

    @Test
    fun anArmWhoseLinkIsDownIsNotAsked() = virtualTest {
        val w = RadioWait()
        var asked = 0
        // a request that would be answered at once: asked, it would read ANSWERED
        val end = w.ask({ true }) { a -> asked++; a.complete(Unit) }
        assertEquals(RadioWait.End.NOT_ASKED, end, "a link already down is not asked")
        assertEquals(0, asked, "no request was made")
    }

    @Test
    fun aReportThatLandsBeforeTheRequestIsMadeIsNotLost() = virtualTest {
        val vt = RigTime.current()
        val w = RadioWait()
        var asked = 0
        // the state read still says up, and the report lands right after it, before the request is enqueued;
        // the request is then never answered (cleared with the queue at the link's end)
        val wait = async { w.ask({ w.linkDown(); false }) { _ -> asked++ } }
        vt.until(1_000, { "a report between the state's read and the ask was lost: the wait did not end" }) { wait.isCompleted }
        assertEquals(RadioWait.End.LINK_DOWN, wait.await())
        assertEquals(1, asked)
    }
}
