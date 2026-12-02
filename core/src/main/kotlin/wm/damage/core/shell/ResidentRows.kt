package wm.damage.core.shell

import wm.damage.core.transport.LinkState
import wm.damage.core.transport.bind
import wm.damage.core.transport.rows

/**
 * Build C4 K3b (`FIRMWARE.md` §8.9, §8.11; decisions D46): whether a list may go on text rows this session. Context for
 * the reader: Adam's own glasses on his own firmware fork (display-rendering work on a personal device). The map of the
 * lists resident in the cache, its windows and its hold, written here first, had no user and left in K3F (decisions D85
 * 3); K4 takes them back from git (`66f03913`) with their first one.
 */
object ResidentRows {
    /** Why a list may not go on text rows this session (§8.9; D46 items 2 and 9) — null where it may: DamageCaps bit
     *  12, ladder stage 6 armed by this session's start with EFFECTS in force ([LinkState.rows]), Global `Cached
     *  text` on ([cachedText]), and a 256 KiB session with BIND, which gives Main its own region. Otherwise the list
     *  keeps C3's pictures, and the caller says this reason in the journal. */
    fun notInForce(st: LinkState, cachedText: Boolean): String? = when {
        st.damageContract < wm.damage.core.wire.DamageMsg.CONTRACT || st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_ROWS == 0 ->
            "this build reports no text rows (DamageCaps bit 12)"
        !st.rows -> "ladder stage 6 is not in force this session"
        !cachedText -> "Global Cached text is off"
        st.cacheSize < wm.damage.core.wire.CfwModes.CACHE2_MAX_RIDERS || !st.bind ->
            "this session's cache is ${st.cacheSize / 1024} KiB${if (st.bind) "" else " without BIND"} — text rows need the 256 KiB session with Main's own region"
        else -> null
    }
}
