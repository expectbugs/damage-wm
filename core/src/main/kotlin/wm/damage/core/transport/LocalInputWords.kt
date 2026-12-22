package wm.damage.core.transport

/**
 * `Local input`'s state in words ([LinkState.localInput]), in parts between " · ": the value the Settings row shows, short enough for its
 * cell; why, short enough for the line under the row; then the whole of it, for the journal (`probe local=state`).
 */
object LocalInputWords {
    const val ON = "on"
    /** How the value starts while it is held back. */
    const val HELD = "held: "
    /** No Settings row shows it: the row is there only on a build that reports DamageCaps bit 10. */
    const val NO_BIT = "not in this firmware"

    fun off(stage: Int) = "off: stage $stage"
    /** A session whose cache of [kib] KiB is too small for DRAW2, which BIND rides with. */
    fun offCache(kib: Int) = "off: cache $kib KiB · DRAW2 needs more: a later start asks again · too small for DRAW2, which local input needs — " +
        "a start after a lapsed lease asks for the size again"
    /** Held back with [stage] armed and [what] held; [record] is why, as the ladder's record keeps it: [lens], then its evidence in brackets. */
    fun held(record: String, stage: Int, what: String): String {
        val reset = "lens reset" + (if (record.startsWith(lens(true, ""))) "? " else " ") + record.substringAfter(" at ").substringBefore(" (")
        return "${HELD}stage $stage armed · until tomorrow: $reset · $what held — $record"
    }
    /** What holds it back: RIGHT's reset is certain, LEFT's link end may be one. */
    fun lens(left: Boolean, at: String) = "a lens ${if (left) "may have restarted" else "restarted"} at $at"

    fun value(words: String) = words.substringBefore(" · ")
    fun why(words: String) = words.split(" · ").getOrElse(1) { "" }
}
