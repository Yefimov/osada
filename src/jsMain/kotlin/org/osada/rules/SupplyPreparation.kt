package org.osada.rules

import org.osada.TerrainType
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.model.Player

/**
 * The logistics policy's **source preparation** ([LogisticsPolicy], owner's timing of 2026-10-21).
 *
 * - A source taken by capture -- a city, port or station whose owner changes to another side --
 *   becomes operational **at the start of the capturing player's next turn**. Recapture restarts
 *   the delay, a city the side owned at the start included. Allied hand-overs never start it:
 *   `CombatApplication.applyHexCapture` does not capture a hex from its own side.
 * - An **unowned station** feeds the side that holds it with a ground formation. Under the policy
 *   that occupation must first be prepared: it becomes operational at the activating player's next
 *   turn start if friendly ground units hold it continuously. Occupation is checked at every turn
 *   hand-over ([beginTurn]), so swapping the holding formation inside a turn does not restart it,
 *   while a station found empty (or enemy-held) at a hand-over is reset.
 * - Sources the side holds when the battle starts are operational from the start ([initialize]).
 *
 * The state lives on the hex ([Hex.supplyPrepPlayer], [Hex.stationHeldBySide]) and is saved, so a
 * reload cannot skip or restart a delay. Every entry point is a no-op unless the policy is on, which
 * keeps maps under any other ruleset byte-identical.
 */
object SupplyPreparation {
    /** Whether [hex] is a kind of place that can be a supply source at all. */
    private fun isFacility(hex: Hex): Boolean =
        hex.station ||
            hex.terrain == TerrainType.CITY.value ||
            hex.terrain == TerrainType.PORT.value ||
            (hex.terrain == TerrainType.AIRFIELD.value && AirSupply.enabled())

    /** A fresh battle: stations held by a ground formation at the start are already operational.
     *  A restored one ([fromRestore]) keeps its saved state. */
    internal fun initialize(
        map: GameMap?,
        fromRestore: Boolean = false,
    ) {
        if (map == null || fromRestore || !LogisticsPolicy.enabled()) return
        forEachHex(map) { hex ->
            hex.supplyPrepPlayer = -1
            hex.stationHeldBySide = if (isUnownedStation(hex)) holderSide(hex) ?: -1 else -1
        }
    }

    /** [player] has just captured [hex]: its supply waits for their next turn start. */
    internal fun onCaptured(
        hex: Hex,
        player: Player,
    ) {
        if (!LogisticsPolicy.enabled() || !isFacility(hex)) return
        hex.supplyPrepPlayer = player.id
        hex.stationHeldBySide = -1
    }

    /**
     * [player]'s turn starts: what they prepared becomes operational, then every unowned station's
     * occupation is checked for the hand-over.
     */
    internal fun beginTurn(
        map: GameMap,
        player: Player,
    ) {
        if (!LogisticsPolicy.enabled()) return
        forEachHex(map) { hex ->
            if (hex.supplyPrepPlayer == player.id) hex.supplyPrepPlayer = -1
            if (isUnownedStation(hex)) {
                refreshOccupation(hex)
            } else {
                hex.stationHeldBySide = -1
            }
        }
    }

    private fun refreshOccupation(hex: Hex) {
        val holder = hex.unit?.takeIf { !it.destroyed && UnitPredicates.isGround(it) }
        val side = holder?.player?.side
        when {
            side == null -> {
                hex.stationHeldBySide = -1
                hex.supplyPrepPlayer = -1
            }
            side != hex.stationHeldBySide -> {
                hex.stationHeldBySide = side
                hex.supplyPrepPlayer = holder.player?.id ?: -1
            }
        }
    }

    /**
     * Whether a source that [RegionalSupply.isSource] would otherwise grant [side] is operational.
     * True whenever the policy is off.
     */
    internal fun operational(
        hex: Hex,
        side: Int,
    ): Boolean =
        when {
            !LogisticsPolicy.enabled() -> true
            isUnownedStation(hex) -> hex.stationHeldBySide == side && hex.supplyPrepPlayer == -1
            else -> hex.supplyPrepPlayer == -1
        }

    /**
     * Why a source of [side] on [hex] is not working yet, for the Supply block: the player whose
     * next turn start makes it operational, and whether that still depends on holding it. Null when
     * the hex is no such source, or is already operational.
     */
    internal fun preparing(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Preparing? {
        if (!LogisticsPolicy.enabled() || operational(hex, side)) return null
        val wouldFeed = RegionalSupply.isSource(map, hex, side, ignorePreparation = true)
        val playerId =
            when {
                !wouldFeed -> -1
                !isUnownedStation(hex) -> hex.supplyPrepPlayer
                // Recorded at a hand-over for this side, or occupied this turn and not yet recorded.
                hex.stationHeldBySide == side -> hex.supplyPrepPlayer
                else -> hex.unit?.player?.id ?: -1
            }
        return if (playerId < 0) null else Preparing(playerId, isUnownedStation(hex))
    }

    /** A source waiting for [playerId]'s next turn start; [needsHolding] for an occupied station. */
    data class Preparing(
        val playerId: Int,
        val needsHolding: Boolean,
    )

    private fun isUnownedStation(hex: Hex): Boolean = hex.station && hex.owner == -1

    private fun holderSide(hex: Hex): Int? =
        hex.unit
            ?.takeIf { !it.destroyed && UnitPredicates.isGround(it) }
            ?.player
            ?.side

    private inline fun forEachHex(
        map: GameMap,
        action: (Hex) -> Unit,
    ) {
        val grid = map.map ?: return
        for (row in grid) for (hex in row) action(hex)
    }
}
