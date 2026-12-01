package wm.damage.core.app

/*
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * POP P1 (`CONTRACT.md` §4.3; POP-spec O4; decisions D11, D15): the one shape of a confirm. Today four cores mark a
 * confirm each its own way (Reader's text, Tmux's flag, Files' and Torrents' objects); they move onto this class in
 * P4, with the confirm sites (`REPLAN.md` §18.3 step 5), so their call sites change once.
 */

/**
 * A confirm before an action (C§4.3): [title] and [body] say what the action does, worded by the window core from its
 * own data (a guarded action's from its allowlist entry, never from a model); [act] labels the action and [cancel] the
 * way out. Cancel is the rest and the act is never at a rest position (`DESIGN.md` §1.7); [double] asks a second time
 * before the act. Text is never cut: a presenter scrolls it.
 */
data class Confirm(
    val title: String,
    val body: String,
    val act: String,
    val cancel: String = "Cancel",
    val double: Boolean = false,
)
