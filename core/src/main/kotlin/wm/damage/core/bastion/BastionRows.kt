package wm.damage.core.bastion

import wm.damage.core.shell.HostSetting
import wm.damage.core.shell.Shell

/**
 * Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC on his own network.
 * The Settings category "Bastion" (build W, R6 P11 option A; the lead's decision B.3; the spec's §2(d)): the bus
 * watcher has rows before it has a window, so the phone supplies them as a HOST category (`Shell.hostCategories`),
 * and a Bastion window built later returns the same rows (the window wins by name; nothing migrates).
 *
 * Rows, in order: `Watcher` — display-only, the PC watcher's state line ([watcherRow]); `Notify · alerts` and
 * `Notify · cleared` — SHARED ([Shell.sharedRow], in `ShellSettings`, Settings' record items); then the phone's own
 * rows ([category]'s `phoneRows`: `Phone · alerts`, `Home unreachable`, kept in the phone's preferences only).
 * Acknowledge is an action on the alert's notice box (POP P3b: [AlertAckDoor]) and on the phone's notification, not a row.
 */
object BastionRows {

    const val CATEGORY = AlertDelivery.CATEGORY
    const val WATCHER = "Watcher"

    /**
     * The category, built ONCE: Settings matches a staged row by identity, so the host keeps this pair and sets
     * `Shell.hostCategories` to it.
     */
    fun category(shell: Shell, phoneRows: List<HostSetting>, rb: RemoteBastion): Pair<String, List<HostSetting>> {
        val rows = listOf(
            watcherRow(rb),
            shell.sharedRow("Notify · alerts", ON_OFF, { onOff(it.notifyAlerts) }, { s, v -> s.copy(notifyAlerts = v == "on") }),
            shell.sharedRow("Notify · cleared", ON_OFF, { onOff(it.notifyCleared) }, { s, v -> s.copy(notifyCleared = v == "on") }),
        ) + phoneRows
        return CATEGORY to rows
    }

    /**
     * Display-only (fix round 1, R1.2(b)): the PC watcher's state line ([RemoteBastion.watcherLine]: "home not
     * answering" while the channel is down), so the watcher's state — an entity that cannot be read, the hub not
     * answering, the watcher off and why — is visible on the glasses. At rest the whole line (fitted to the value
     * cell like every host row's answer); while adjusting, scroll walks it part by part (its " · " parts) so each
     * part can be read whole. A tap keeps nothing: there is no value to set.
     */
    fun watcherRow(rb: RemoteBastion): HostSetting =
        HostSetting(WATCHER,
            { val line = rb.watcherLine(); val parts = line.split(" · "); if (parts.size > 1) listOf(line) + parts else parts },
            { rb.watcherLine() },
            { /* display-only: a tap on any part keeps nothing (nothing is set, nothing to report) */ })

    private val ON_OFF = listOf("on", "off")
    private fun onOff(b: Boolean) = if (b) "on" else "off"
}
