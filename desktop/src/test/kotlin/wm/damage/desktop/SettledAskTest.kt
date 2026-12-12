package wm.damage.desktop

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/**
 * POP P7c (item 0): the rig's one form of a read of the shell on its loop (`askSettled`, P7H's form). Context for the reader: Adam's
 * own glasses on his own firmware fork; `--selfcheck` and `--snapshot` read the shell on its loop at settled moments. A null from
 * `Shell.sampleIdle` is the loop not idle at the ask — never an answer: `--selfcheck` once read it as one and failed a notice's row
 * check on a message that happened to be on the loop (`SelfCheck.kt`, the notice's action with no door).
 */
class SettledAskTest {
    @Test
    fun aNullAskIsAskedAgainAndNeverReadAsTheAnswer_P7c(): Unit = runBlocking {
        var asks = 0
        assertEquals("said", askSettled(5_000, { true }) { if (++asks < 3) null else "said" }, "two asks met a busy loop; the third is the answer")
        assertEquals(3, asks, "each ask one evaluation")
        var quiet = 0
        var asked = 0
        assertEquals("said", askSettled(5_000, { ++quiet > 2 }) { asked++; "said" }, "a shell that settles is asked once it has")
        assertEquals(1, asked, "nothing is asked before the shell is quiet")
        assertEquals(null, askSettled(50, { false }) { "never" }, "a shell that never settles answers null at the bound: the caller says so")
    }
}
