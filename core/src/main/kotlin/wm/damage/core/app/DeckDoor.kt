package wm.damage.core.app

import kotlinx.serialization.json.JsonElement

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P6a (POP-spec §1 item 9, O3, O9; decisions D15, D26, D201 L1): the agent's door. A Claude Code session on his PC
 * shows him a deck or asks him something through `tools/damage-show`, which holds the local secret as device `local` and
 * calls ONE action on the `app` lane: `decks` `show {deck}`, never queued (`(conn, k)`), its target the deck's id. The
 * lane checks the connection at apply time (`AppNet.deckOp`: ended, then the local secret's holder only) and hands the op
 * to the door on the core executor; the door raises on the record as the agent `claude` through [NoticeCore.raiseAgent],
 * where the PC numbers the occurrence. The deck's document is served by address, `decks/<id>` ([SCOPE]), a PC-served scope
 * the tool's wait and the glasses' presenter read. The door's implementation is the PC's (`desktop`'s `Decks`).
 */
fun interface DeckDoor {
    /** One `show` op ([op]: its params' `deck`, its one target the deck's id), on the core executor; [reply] gets the
     *  answer and what it made (the deck's state), once, on the executor. */
    fun show(op: Op, reply: (Answer, JsonElement?) -> Unit)

    companion object {
        /** The window name on the lane: not a record window, so never in a contract's shared set. */
        const val WINDOW = "decks"
        const val SHOW = "show"
        /** A deck's address and scope: `decks/<id>`. */
        const val SCOPE = "decks/"

        fun scopeOf(id: String): String = SCOPE + id

        /** POP P6d: the address of deck [id]'s [k]th picture as the PC made it for the card: `decks/<id>/<k>`. */
        fun pictureOf(id: String, k: Int): String = "$SCOPE$id/$k"
    }
}
