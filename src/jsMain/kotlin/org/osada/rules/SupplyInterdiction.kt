package org.osada.rules

import org.osada.model.GameMap

/**
 * What enemies do to a side's regional supply route ([RegionalSupply]): which hexes a known enemy
 * CLOSES by standing on them, and the surcharge it PROJECTS on entering the hexes around it.
 * Split out of [RegionalSupply] (2026-10-21) when the logistics policy's version 2 made these two
 * different things.
 *
 * Only enemies the side can see count (`UnitConcealment.isVisibleTo`), destroyed and air units
 * never do, and nothing here is cached: removing an enemy removes its interdiction at the next
 * search. Ordinary movement and combat ZOC are not touched -- this reads units, it writes nothing.
 */
internal object SupplyInterdiction {
    /** Before version 2: each projecting enemy adds this to the six hexes beside it, uncapped. */
    const val ENEMY_AURA_COST = 4

    /** Version 2: the surcharge by hex distance (index) 1..3 -- 4 / 2 / 1. Trial values. */
    val GRADIENT = intArrayOf(0, 4, 2, 1)

    /** Version 2: the most interdiction one hex can carry, whatever the enemies around it. */
    const val GRADIENT_CAP = 8

    /**
     * One side's search inputs, computed once per search and shared by `routeCost` and
     * `costField`, so the unit card and the Supply map view price every hex alike.
     *
     * Under version 2 (owner, 2026-10-21) [blocked] holds every visible enemy ground formation --
     * a `No ZOC` one included -- while only those projecting a zone of control feed [surcharge];
     * [roadEdges] makes roads count per edge ([RoadNetwork]). Before it, only projecting formations
     * did either, and a road bit anywhere in the entered hex was a road.
     */
    class Interdiction(
        val blocked: Set<Int>,
        val surcharge: IntArray,
        val roadEdges: Boolean,
    )

    fun forSide(
        map: GameMap,
        side: Int,
    ): Interdiction {
        val v2 = LogisticsPolicy.interdictionGradient()
        val projecting = knownEnemyCells(map, side)
        val blocked = if (v2) knownOccupiedCells(map, side) else projecting
        return Interdiction(blocked, enemySurcharge(map, projecting), roadEdges = v2)
    }

    /**
     * The surcharge on entering every hex, `row * cols + col`, from the projecting [enemies]:
     *
     * - version 2 ([LogisticsPolicy.interdictionGradient]): [GRADIENT] by hex distance, whatever the
     *   enemy's weapon range, summed over enemies and capped at [GRADIENT_CAP] per hex, so a few units
     *   can interdict a corridor without distant overlapping auras closing a whole region;
     * - before it: [ENEMY_AURA_COST] on each adjacent hex, uncapped, as schema 23 shipped.
     *
     * A route cost, never a direct cut of the refill percentage. The enemy's own hex is closed
     * ([Interdiction.blocked]), not surcharged.
     */
    fun enemySurcharge(
        map: GameMap,
        enemies: Set<Int>,
    ): IntArray {
        val out = IntArray(map.rows * map.cols)
        val gradient = LogisticsPolicy.interdictionGradient()
        val reach = if (gradient) GRADIENT.lastIndex else 1
        enemies.forEach { cell -> addAura(map, out, cell, reach, gradient) }
        if (gradient) out.indices.forEach { out[it] = out[it].coerceAtMost(GRADIENT_CAP) }
        return out
    }

    private fun addAura(
        map: GameMap,
        out: IntArray,
        cell: Int,
        reach: Int,
        gradient: Boolean,
    ) {
        val er = cell / map.cols
        val ec = cell % map.cols
        val rows = (er - reach).coerceAtLeast(0)..(er + reach).coerceAtMost(map.rows - 1)
        val cols = (ec - reach).coerceAtLeast(0)..(ec + reach).coerceAtMost(map.cols - 1)
        rows.forEach { r ->
            cols.forEach { c ->
                val d = HexGeometry.distance(er, ec, r, c)
                if (d in 1..reach) out[r * map.cols + c] += if (gradient) GRADIENT[d] else ENEMY_AURA_COST
            }
        }
    }

    /** Hexes held by enemy ground formations [side] can see and that exert a zone of control. */
    fun knownEnemyCells(
        map: GameMap,
        side: Int,
    ): Set<Int> = knownEnemies(map, side, projectingOnly = true)

    /** Hexes physically held by an enemy ground formation [side] can see, `No ZOC` or not. */
    fun knownOccupiedCells(
        map: GameMap,
        side: Int,
    ): Set<Int> = knownEnemies(map, side, projectingOnly = false)

    private fun knownEnemies(
        map: GameMap,
        side: Int,
        projectingOnly: Boolean,
    ): Set<Int> =
        map.units
            .asSequence()
            .filter { enemy ->
                !enemy.destroyed &&
                    enemy.player?.side != side &&
                    !UnitPredicates.isAir(enemy) &&
                    (!projectingOnly || UnitCapabilities.projectsZoneOfControl(enemy)) &&
                    UnitConcealment.isVisibleTo(enemy, side)
            }.mapNotNull { enemy -> enemy.getPos()?.let { cellKey(map, it.row, it.col) } }
            .toSet()
}
