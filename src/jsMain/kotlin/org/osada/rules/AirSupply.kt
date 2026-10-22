package org.osada.rules

import org.osada.TerrainType
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.model.isWorking
import org.osada.rules.ruleset.LogisticsPolicyVersions

/**
 * **Airfields as supply sources** -- the logistics policy's version 4 (owner, 2026-10-22: *"let
 * every airfield hand out supply"*, and *"enemy air defence should hinder air supply: an airfield
 * surrounded by enemy flak, whose range blocks supply from the map edge or the nearest city, does
 * not supply"*). OSADA's rule, not Open General's; Author's Vision never runs it.
 *
 * A working airfield hex its side holds ([AirfieldOwnership.servesSide], so the unflagged hexes of
 * a flagged field count) is a source like a city, port or station -- authored or sapper-built --
 * while it keeps an **air corridor**: a chain of hexes, terrain ignored, from the airfield to a map
 * edge or to an operational friendly city, port or station, none of them inside the reach of a known
 * enemy air defence ([AirDefenceSupport.groundReach]: an AD battery's range of fire, a FlaK's
 * `flak_range`, one hex for `AD Support` and the like). The airfield's own hex counts: an airfield
 * under enemy flak receives nothing. Enemy ground units on the way do not close the sky; only their
 * air defence does.
 *
 * As with ground interdiction ([SupplyInterdiction]), only enemies the side can see count, so the
 * Supply view never reveals a hidden battery, and nothing is cached: destroying or driving off the
 * flak reopens the corridor at the next search. Fighters do not close it -- the owner asked about
 * anti-aircraft fire -- and a captured airfield prepares like any captured source
 * ([SupplyPreparation]). Trial rule, not tuned balance.
 */
internal object AirSupply {
    fun enabled(): Boolean =
        LogisticsPolicy.version() >= LogisticsPolicyVersions.AIRFIELD_SOURCES && RegionalSupply.enabled()

    /** Whether [hex] feeds [side] as an airfield: friendly, prepared and with an open corridor. */
    fun isAirSource(
        map: GameMap,
        hex: Hex,
        side: Int,
        ignorePreparation: Boolean,
    ): Boolean =
        enabled() &&
            isFriendlyAirfield(map, hex, side) &&
            (ignorePreparation || fieldOperational(map, hex, side)) &&
            corridorOpen(map, hex, side)

    /** Whether [hex] is a friendly, prepared airfield that only enemy air defence keeps from
     *  supplying -- the Supply block says so. */
    fun corridorBlockedAt(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Boolean =
        enabled() &&
            isFriendlyAirfield(map, hex, side) &&
            !isGroundSupplySource(map, hex, side) &&
            fieldOperational(map, hex, side) &&
            !corridorOpen(map, hex, side)

    /** Whether [hex] is a working airfield [side] holds -- a source if its corridor is open. */
    fun isFriendlyAirfield(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Boolean {
        val pos = hex.getPos()
        return hex.isWorking(TerrainType.AIRFIELD.value) && AirfieldOwnership.servesSide(map, pos.row, pos.col, side)
    }

    /**
     * Whether every flagged hex of the field [hex] belongs to has finished preparing after its
     * capture, so an unflagged runway hex waits with the flag that speaks for it.
     */
    fun fieldOperational(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Boolean {
        val pos = hex.getPos()
        return AirfieldOwnership.fieldHexes(map, pos.row, pos.col).all { part ->
            part.owner == -1 || SupplyPreparation.operational(part, side)
        }
    }

    /** Whether the airfield on [hex] has an air corridor for [side] (see the class comment):
     *  a breadth-first search over the hexes no known enemy air defence reaches. */
    fun corridorOpen(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Boolean {
        val grid = map.map ?: return false
        val covered = coveredCells(map, side)
        val pos = hex.getPos()
        val start = cellKey(map, pos.row, pos.col)
        val seen = BooleanArray(map.rows * map.cols)
        seen[start] = true
        val queue = ArrayDeque<Int>()
        if (!covered[start]) queue.addLast(start)
        var open = false
        while (!open && queue.isNotEmpty()) {
            val cell = queue.removeFirst()
            open = corridorEnds(map, grid[cell / map.cols][cell % map.cols], cell != start, side)
            if (!open) enqueueClear(map, cell, covered, seen, queue)
        }
        return open
    }

    /** A corridor ends at a map edge, or at a working friendly city, port or station. */
    private fun corridorEnds(
        map: GameMap,
        hex: Hex,
        beyondStart: Boolean,
        side: Int,
    ): Boolean {
        val pos = hex.getPos()
        val edge = pos.row == 0 || pos.col == 0 || pos.row == map.rows - 1 || pos.col == map.cols - 1
        return edge || (beyondStart && isGroundSupplySource(map, hex, side))
    }

    private fun enqueueClear(
        map: GameMap,
        cell: Int,
        covered: BooleanArray,
        seen: BooleanArray,
        queue: ArrayDeque<Int>,
    ) {
        HexGeometry.getAdjacent(cell / map.cols, cell % map.cols).forEach { next ->
            val inside = next.row in 0 until map.rows && next.col in 0 until map.cols
            val key = cellKey(map, next.row, next.col)
            if (inside && !seen[key] && !covered[key]) {
                seen[key] = true
                queue.addLast(key)
            }
        }
    }

    /**
     * Every hex inside the reach of a known enemy ground air defence, `row * cols + col`. Hidden,
     * destroyed and air formations count for nothing.
     */
    fun coveredCells(
        map: GameMap,
        side: Int,
    ): BooleanArray {
        val out = BooleanArray(map.rows * map.cols)
        map.units
            .asSequence()
            .filter { enemy ->
                !enemy.destroyed &&
                    enemy.player?.side != side &&
                    !UnitPredicates.isAir(enemy) &&
                    UnitConcealment.isVisibleTo(enemy, side)
            }.forEach { enemy ->
                val pos = enemy.getPos()
                val reach = AirDefenceSupport.groundReach(enemy)
                if (pos != null && reach > 0) mark(map, out, pos.row, pos.col, reach)
            }
        return out
    }

    private fun mark(
        map: GameMap,
        out: BooleanArray,
        er: Int,
        ec: Int,
        reach: Int,
    ) {
        val rows = (er - reach).coerceAtLeast(0)..(er + reach).coerceAtMost(map.rows - 1)
        val cols = (ec - reach).coerceAtLeast(0)..(ec + reach).coerceAtMost(map.cols - 1)
        rows.forEach { r ->
            cols.forEach { c ->
                if (HexGeometry.distance(er, ec, r, c) <= reach) out[r * map.cols + c] = true
            }
        }
    }
}
