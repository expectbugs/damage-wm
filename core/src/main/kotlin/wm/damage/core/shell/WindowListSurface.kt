package wm.damage.core.shell

import wm.damage.core.local.BoundList
import wm.damage.core.local.BoundSurface

/**
 * What the shell's list holder (`Shell`'s `ListBind`) needs of the
 * surface its list is offered through — the rules' [BoundSurface], the list it offers once its staging is counted
 * ([offered], set by the holder's poll), and the view its staging is painted from ([view]). Main's ([MainSurface]) and a
 * window's ([WindowListSurface]). Context for the reader: Adam's own glasses on his own firmware fork; display and input
 * work on a personal device. Loop-confined.
 */
interface ListSurface : BoundSurface {
    var offered: BoundList?
    /** The list view the staging is painted from; null when its window's list is not in front. */
    fun view(): WindowView.ListView?
}

/**
 * The surface a window's list is bound through (glasses list 1, entries 3–5, slot 0). [bound] is the list the holder
 * offers ([offered]) while its staging's key
 * matches the view in front ([matches]: the window, its list level and its `ListModel` — not its title — its
 * row count, the layout and the planes: `Shell.windowListMatches`); [view], [row] and [setRow] are those of [front] — the view in front while
 * nothing is staged, else the staged view while it is in front, else none (a staging is never painted from another); [shift]
 * is 0 — the phone's cursor is an index, as Main's ([MainSurface.shift]). Cleared at a session start, the staging's drop
 * and a key mismatch by what it reads: [offered] is the holder's, the key the shell's. Loop-confined.
 */
class WindowListSurface(private val front: () -> WindowView.ListView?, private val matches: () -> Boolean,
                        /** A long list's window — [view] is then its 64 slots, [row] and [setRow] the glasses' cursor in it. */
                        private val window: () -> RowWindow?) : ListSurface {
    override var offered: BoundList? = null

    override fun view(): WindowView.ListView? = front()?.let { v -> window()?.view(v) ?: v }

    override fun bound(): BoundList? = offered?.takeIf { matches() }

    override fun row(): Int = front()?.model?.cursor?.let { c -> window().let { w -> if (w == null) c else w.cursorOf(c) ?: -1 } } ?: -1

    /** row := [row] — an adoption (P3) or a tap's correction (the tap rule (4)): the lens drew it. */
    override fun setRow(row: Int) { front()?.model?.cursor = window()?.rowAt(row) ?: row }

    override fun shift(from: BoundList, to: BoundList): Int = 0
}
