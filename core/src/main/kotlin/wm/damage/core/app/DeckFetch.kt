package wm.damage.core.app

import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlinx.serialization.json.JsonObject
import wm.damage.core.util.Log

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6b (D209 ruling 2; `CONTRACT.md` §7.1 "doc? (a deck's document, by address)"): a deck's card fetched by its address,
 * `decks/<id>` ([DeckDoor.SCOPE], the PC-served scope P6a built), for the glasses' presenter — at the notice's arrival, off the
 * shell's loop. The scope is held only while fetching: its first description is the card, and the scope is let go at once (the
 * PC describes every held deck scope again on each change of an agent's record). A card not here yet stays wanted: a lane that
 * drops leaves it away, and the next welcome asks for it again without him; a refusal is kept in words for his tap, which
 * asks again. Nothing here waits on a clock. The phone's lane is its working copy's ([overCopy]); the PC's shell reads its own
 * store ([local]). Every field is under [lock]; the lane's own calls run on [ex], never the caller's thread.
 */
class DeckFetch(private val lane: Lane, private val ex: Executor = single()) : AutoCloseable {

    /** Where the scopes are read. */
    interface Lane {
        /** True while a description can arrive (any thread; a field read). */
        fun up(): Boolean
        /** Ask for [scope]'s description: it comes as [described] or [refused]. False: not asked now (no connection). */
        fun hold(scope: String): Boolean
        /** Stop following [scope]. */
        fun release(scope: String)
    }

    /** What the shell is told: the card for [address] is here. Any thread; returns at once. */
    fun interface Sink {
        fun got(address: String, desc: JsonObject)
        /** POP P6c: the PC refused [address] ([why], in words) — what Files' open of a file that is no card is told. */
        fun notGot(address: String, why: String) {}
    }

    private enum class State { FETCHING, AWAY, FAILED, GONE }
    private class Entry(var state: State, var why: String = "")

    private val lock = Any()
    private val wanted = LinkedHashMap<String, Entry>()
    @Volatile private var sink: Sink? = null

    /** A shell's stack takes the cards from here on (the fetch outlives stacks, as the notice mirror does). */
    fun attach(s: Sink) { sink = s }
    fun detach(s: Sink) { if (sink === s) sink = null }

    /** Fetch [address]'s card. One fetching, or away until the next welcome, is left as it is; one refused is asked again. */
    fun want(address: String) {
        if (!address.startsWith(DeckDoor.SCOPE)) {
            Log.w(TAG, "a card's address \"$address\" is not a deck's scope (${DeckDoor.SCOPE}<id>): not fetched")
            return
        }
        synchronized(lock) {
            val e = wanted[address]
            if (e != null && (e.state == State.FETCHING || e.state == State.AWAY)) return
            wanted[address] = Entry(State.FETCHING)
        }
        ex.execute { ask(address) }
    }

    /** POP P6c: a description can arrive now (the PC's lane is up). */
    fun up(): Boolean = lane.up()

    /** POP P6b (ruling 2): what his tap on a box whose card is not here says, in words — and the card is asked for again. */
    fun why(address: String): String {
        val e = synchronized(lock) { wanted[address]?.let { it.state to it.why } }
        want(address)
        return when (e?.first) {
            null, State.FETCHING -> if (lane.up()) ON_ITS_WAY else AWAY
            State.AWAY -> AWAY
            State.FAILED -> "The PC could not send the card (${e.second}); it is asked again"
            State.GONE -> "The PC has no such card (${e.second})"
        }
    }

    /** POP P6d: where a card's picture stands, for the words its place says until its pixels are here — asked for again. */
    enum class Look { ON_ITS_WAY, AWAY, FAILED, GONE }

    fun look(address: String): Look {
        val e = synchronized(lock) { wanted[address]?.state }
        want(address)
        return when (e) {
            null, State.FETCHING -> if (lane.up()) Look.ON_ITS_WAY else Look.AWAY
            State.AWAY -> Look.AWAY
            State.FAILED -> Look.FAILED
            State.GONE -> Look.GONE
        }
    }

    // ---- the lane's (its reading thread, or the fetch's own: hand off, never block) ----

    /** The scopes to ask for at a welcome: every card not here (the phone's working copy subscribes them with the record). */
    fun pending(): List<String> = synchronized(lock) { wanted.filterValues { it.state != State.GONE }.keys.toList() }

    /** A welcome: the scopes [pending] named are asked on the new connection. */
    fun welcome(asked: List<String>) = synchronized(lock) {
        for (a in asked) wanted[a]?.takeIf { it.state != State.GONE }?.state = State.FETCHING
    }

    /** The lane is down: what was fetching is away until the next welcome. */
    fun down() = synchronized(lock) {
        for (e in wanted.values) if (e.state == State.FETCHING) e.state = State.AWAY
    }

    /** [scope]'s description: the card, when it is one this fetch wanted — handed to the shell, the scope let go. */
    fun described(scope: String, desc: JsonObject) {
        if (synchronized(lock) { wanted.remove(scope) } == null) return     // another watcher's scope, or a second description
        ex.execute { letGo(scope) }
        val s = sink
        if (s != null) s.got(scope, desc)
        else Log.i(TAG, "the card $scope came while no shell was attached: the next box that names it fetches it again")
    }

    /** [scope] refused by the PC: kept in words for his tap (names nothing: gone; any other: asked again at the next welcome). */
    fun refused(scope: String, a: Answer.Refused) {
        synchronized(lock) {
            val e = wanted[scope] ?: return
            e.state = if (a.code == Answer.UNKNOWN) State.GONE else State.FAILED
            e.why = a.reason
        }
        Log.w(TAG, "the card $scope was not fetched: ${a.reason} (${a.code})")
        ex.execute { letGo(scope) }
        sink?.notGot(scope, a.reason)
    }

    override fun close() {
        (ex as? ExecutorService)?.shutdown()
    }

    private fun ask(address: String) {
        val asked = try {
            lane.up() && lane.hold(address)
        } catch (e: Exception) {
            Log.w(TAG, "the card $address could not be asked for (${e::class.simpleName}: ${e.message}); the next welcome asks again")
            false
        }
        if (!asked) synchronized(lock) { wanted[address]?.takeIf { it.state == State.FETCHING }?.state = State.AWAY }
    }

    private fun letGo(scope: String) = try {
        lane.release(scope)
    } catch (e: Exception) {
        Log.w(TAG, "the card's scope $scope could not be let go (${e::class.simpleName}: ${e.message}); the connection's end drops it")
    }

    companion object {
        private const val TAG = "decks"
        const val ON_ITS_WAY = "The card is on its way from the PC; tap again in a moment"
        const val AWAY = "The PC is out of reach; the card comes when it is back"
        /** POP P6cF (ruling 4): Files' words — a card that lands while he has something else up waits for his next open. */
        const val AWAY_AGAIN = "The PC is out of reach; open the file again when it is back"

        private fun single(): ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "damage-deck-fetch").apply { isDaemon = true } }

        /** The phone's: the scopes asked on its working copy's lane, every card not here asked again at each welcome. */
        fun overCopy(wc: WorkingCopy): DeckFetch {
            val f = DeckFetch(object : Lane {
                override fun up(): Boolean = wc.reach is AppClient.Reach.Up && wc.client != null
                override fun hold(scope: String): Boolean = wc.client?.subscribe(scope, null) ?: false
                override fun release(scope: String) { wc.client?.unsubscribe(scope) }
            })
            wc.laneWatchers += object : WorkingCopy.LaneWatcher {
                override fun subs(): List<String> = f.pending().also { f.welcome(it) }
                override fun described(scope: String, desc: JsonObject) = f.described(scope, desc)
                override fun refused(scope: String, a: Answer.Refused) = f.refused(scope, a)
                override fun reach(r: AppClient.Reach) { if (r !is AppClient.Reach.Up) f.down() }
            }
            return f
        }

        /** The PC's own shell: the store read in this process ([describe]: `Decks.describe`), on the fetch's thread. */
        fun local(describe: (String) -> JsonObject?): DeckFetch = local(single(), describe)

        /** [local] with the lane's calls on [ex]: a test rig's own (the stepped rig runs them in its step). A second form,
         *  not a last parameter, because the callers pass [describe] as a trailing lambda. */
        fun local(ex: Executor, describe: (String) -> JsonObject?): DeckFetch {
            lateinit var f: DeckFetch
            f = DeckFetch(object : Lane {
                override fun up() = true
                override fun hold(scope: String): Boolean {
                    val d = try {
                        describe(scope)
                    } catch (e: Exception) {
                        f.refused(scope, Answer.Refused("$scope could not be read (${e::class.simpleName}: ${e.message})", Answer.RETRY))
                        return true
                    }
                    if (d == null) f.refused(scope, Answer.Refused("$scope names nothing on this PC", Answer.UNKNOWN)) else f.described(scope, d)
                    return true
                }
                override fun release(scope: String) {}
            }, ex)
            return f
        }
    }
}
