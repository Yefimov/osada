package org.osada.multiplayer.ui

import org.osada.i18n.I18n

/**
 * Why a lobby's Start (or Ready) cannot be pressed yet, said beside the button rather than left to
 * a disabled control (`pending-features.md` UX-4). Pure: the client hands it the room as it stands
 * and renders whatever sentence comes back; null means nothing is missing.
 */
internal object LobbyBlockers {
    /** One seat as the blocker reads it. */
    data class Seat(
        val name: String,
        val ready: Boolean,
        val connected: Boolean,
        val hasCommander: Boolean = true,
    )

    /** The first thing missing before the host can start, as an i18n key and its arguments. */
    fun start(
        seats: List<Seat>,
        minimum: Int,
        maximum: Int,
        contentChosen: Boolean,
    ): Pair<String, Map<String, Any>>? {
        val absent = seats.filter { !it.connected }
        val unready = seats.filter { it.connected && !it.ready }
        val noCommander = seats.filter { it.connected && !it.hasCommander }
        return when {
            !contentChosen -> "multiplayer.blocker.choose_battle" to emptyMap()
            seats.size < minimum ->
                "multiplayer.blocker.need_players" to mapOf("count" to minimum - seats.size, "min" to minimum)
            seats.size > maximum -> "multiplayer.blocker.too_many" to mapOf("max" to maximum)
            absent.isNotEmpty() -> "multiplayer.blocker.disconnected" to mapOf("names" to names(absent))
            noCommander.isNotEmpty() -> "multiplayer.blocker.no_commander" to mapOf("names" to names(noCommander))
            unready.isNotEmpty() -> "multiplayer.blocker.not_ready" to mapOf("names" to names(unready))
            else -> null
        }
    }

    /** Why this player's own Ready is disabled: the commander setup issues first, then the battle. */
    fun ready(
        setupIssues: List<String>,
        contentChosen: Boolean,
        isHost: Boolean,
    ): String? =
        when {
            setupIssues.isNotEmpty() -> setupIssues.joinToString(" ")
            !contentChosen ->
                I18n.t(if (isHost) "multiplayer.blocker.choose_battle" else "multiplayer.blocker.wait_for_battle")
            else -> null
        }

    fun text(blocker: Pair<String, Map<String, Any>>?): String? = blocker?.let { (key, args) -> I18n.t(key, args) }

    private fun names(seats: List<Seat>): String = seats.joinToString(", ") { it.name }
}
