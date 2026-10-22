package org.osada.rules

import org.osada.MovMethod
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.movTable

/**
 * The Supply map view's question (`ui/SupplyAreaOverlay`): what would a ground formation of one
 * side be resupplied with if it stood on this hex, as that side knows the map?
 *
 * The answer is assembled from the very terms resupply applies -- [SupplyContextRules.groundContext]
 * for the hex's terrain, road or rail, ground and adjacent enemies, [RegionalSupply]'s route share
 * when that rule is on, a friendly depot alongside, and an efile's restricting `supply_ex` -- so the
 * shading never claims a number the Supply action would not give. Two deliberate differences, both
 * about knowledge rather than rules:
 *
 * - **Only seen enemies count**, as in [SupplyInterdiction.knownEnemyCells]: the view must not price a
 *   unit the player has not found.
 * - **No reading in or beside the fog of war** ([Status.FOG]). A hex next to an unseen one could
 *   have a hidden enemy alongside, and shading it as if it had none would let a player probe the
 *   fog by the colours. So only hexes whose whole neighbourhood is in sight are read.
 *
 * View only: never consulted by the rules, never sent to a peer.
 */
internal object HexSupply {
    private const val PERCENT = 100
    private const val IMPASSABLE = 255

    enum class Status {
        /** Read: [Reading.context] holds the terms. */
        SUPPLIED,

        /** In, or beside, the fog of war: nothing is claimed. */
        FOG,

        /** A seen enemy stands here. */
        ENEMY,

        /** No ground formation can stand here (open water, impassable terrain). */
        NO_FOOTING,

        /** The efile's `supply_ex` allows resupply only beside a depot or in/beside a city or port. */
        RESTRICTED,
    }

    class Reading(
        val status: Status,
        val context: SupplyContext? = null,
    ) {
        /** The share of a full refill to shade with, or null for an unshaded hex. */
        val percent: Int?
            get() =
                when (status) {
                    Status.SUPPLIED -> context?.efficiencyPercent?.coerceIn(0, PERCENT)
                    Status.RESTRICTED -> 0
                    else -> null
                }
    }

    /** The per-map inputs, looked up once for a whole field instead of once per hex. */
    class View(
        val map: GameMap,
        val side: Int,
    ) {
        internal val seenEnemies: Set<Int> = seenEnemyCells(map, side)
        internal val routeCosts: IntArray? = if (RegionalSupply.enabled()) RegionalSupply.costField(map, side) else null
        internal val footing: List<Int>? = movTable.getOrNull(MovMethod.LEG.value)
        internal val logistics: Boolean = LogisticsPolicy.enabled()
    }

    fun read(
        view: View,
        row: Int,
        col: Int,
    ): Reading {
        val map = view.map
        val hex = map.map?.getOrNull(row)?.getOrNull(col)
        val cell = row * map.cols + col
        val pos = Cell(row, col)
        return when {
            hex == null || (view.footing?.getOrNull(hex.terrain) ?: 0) >= IMPASSABLE -> Reading(Status.NO_FOOTING)
            !clearView(map, row, col, view.side) -> Reading(Status.FOG)
            cell in view.seenEnemies -> Reading(Status.ENEMY)
            depotBeside(map, pos, view.side) -> Reading(Status.SUPPLIED, depotReading(view, hex, cell))
            restricted(map, pos) -> Reading(Status.RESTRICTED)
            else -> {
                val adjacent =
                    HexGeometry
                        .getAdjacent(
                            row,
                            col,
                        ).count { it.row * map.cols + it.col in view.seenEnemies }
                val access = accessAt(view, cell)
                val logistics =
                    if (access != null && view.logistics) LogisticsPolicy.terms(map, hex, pos, view.side) else null
                Reading(Status.SUPPLIED, SupplyContextRules.groundContext(hex, adjacent, access, logistics))
            }
        }
    }

    private fun accessAt(
        view: View,
        cell: Int,
    ): RegionalSupply.Access? =
        view.routeCosts?.let { costs ->
            val cost = costs[cell].takeIf { it != RegionalSupply.NO_ROUTE }
            RegionalSupply.Access(RegionalSupply.percentFor(cost), cost)
        }

    /** A connected depot alongside: OG's full refill, or under the logistics policy the route's share. */
    private fun depotReading(
        view: View,
        hex: Hex,
        cell: Int,
    ): SupplyContext {
        val access = accessAt(view, cell)
        val pos = hex.getPos()
        val holder =
            if (LogisticsReserves.enabled()) {
                LogisticsReserves.supplierAt(
                    view.map,
                    pos.row,
                    pos.col,
                    view.side,
                )
            } else {
                null
            }
        return if (holder != null) {
            // Version 3: the reserve funds up to a full refill, whatever the route.
            SupplyContext(
                efficiencyPercent = PERCENT,
                source = SupplySource.DEPOT,
                regionalPercent = access?.percent,
                regionalRouteCost = access?.routeCost,
                deliveryCeiling = LogisticsPolicy.FACILITY_CEILING,
                reserve = LogisticsReserves.terms(view.map, holder, view.side),
            )
        } else if (view.logistics && access != null) {
            LogisticsPolicy.depotContext(access, SupplyPreparation.preparing(view.map, hex, view.side))
        } else {
            SupplyContext(PERCENT, SupplySource.DEPOT)
        }
    }

    /** Whether [side] sees ([row], [col]) and every hex beside it. Off-map neighbours count as
     *  seen: nothing can hide there. */
    private fun clearView(
        map: GameMap,
        row: Int,
        col: Int,
        side: Int,
    ): Boolean =
        (listOf(Cell(row, col)) + HexGeometry.getAdjacent(row, col)).all { next ->
            map.map
                ?.getOrNull(next.row)
                ?.getOrNull(next.col)
                ?.isSpotted(side) ?: true
        }

    /** An efile's restricting `supply_ex` with no depot alongside ([DepotSupply.permitsSupply]). */
    private fun restricted(
        map: GameMap,
        pos: Cell,
    ): Boolean =
        DepotSupply.enabled() && !(DepotSupply.citiesSupply() && SupplyFacilities.inOrBesideCityOrPort(map, pos))

    /** [DepotSupply.supplierFor]'s question for a formation of [side] that is not itself a depot. */
    private fun depotBeside(
        map: GameMap,
        pos: Cell,
        side: Int,
    ): Boolean =
        if (LogisticsReserves.enabled()) {
            LogisticsReserves.supplierAt(map, pos.row, pos.col, side) != null
        } else {
            DepotSupply.depotsEnabled() &&
                HexGeometry.getAdjacent(pos.row, pos.col).any { next ->
                    map.map
                        ?.getOrNull(next.row)
                        ?.getOrNull(next.col)
                        ?.unit
                        ?.let { DepotSupply.serves(map, it, side, false) } == true
                }
        }

    /** Hexes whose ground formation is an enemy of [side] that [side] can see -- the formations
     *  [SupplyContextRules.countAdjacentEnemies] would count, less the ones still hidden. */
    private fun seenEnemyCells(
        map: GameMap,
        side: Int,
    ): Set<Int> {
        val grid = map.map ?: return emptySet()
        val out = HashSet<Int>()
        for (row in 0 until map.rows) {
            for (col in 0 until map.cols) {
                val enemy = grid[row][col].unit?.takeIf { !it.destroyed && it.player?.side != side }
                if (enemy != null && UnitConcealment.isVisibleTo(enemy, side)) out += row * map.cols + col
            }
        }
        return out
    }
}
