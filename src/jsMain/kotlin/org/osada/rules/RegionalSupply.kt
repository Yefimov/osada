package org.osada.rules

import org.osada.MovMethod
import org.osada.RoadType
import org.osada.TerrainType
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Hex
import org.osada.model.getPlayer
import org.osada.model.isWorking
import org.osada.movTable
import org.osada.rules.ruleset.ActiveRuleset
import org.osada.rules.ruleset.RuleKey

/**
 * **Regional supply** ([RuleKey.REGIONAL_SUPPLY]): OSADA's own logistics rule, not Open General's
 * (owner's request and parameters, 2026-10-09; design `docs/design/regional-supply.md` §3).
 *
 * A ground formation's resupply is capped by how hard the way back to the nearest friendly
 * **source** is -- a working city or port its side owns, or a railway station its side owns or
 * holds. Nothing is drawn: the route is a computation, and the unit card explains the result.
 *
 * **The route.** A cheapest path from the formation to a source, priced like a supply column on
 * wheels ([STEP_COST_ROW]): a road or railway hex costs 1, open ground 2, forest and hills more,
 * and a hex a column can only crawl into (swamp, mountain, an unbridged river) [CRAWL_COST].
 * Ocean, impassable rivers and escarpments carry nothing. The cost is what entering each hex after
 * the formation's own costs, the source included; a formation standing on a source pays nothing.
 *
 * **Enemies.** Owner: *"a unit of the enemy makes the imagined route around it dearer, so the
 * supply has to look for a way round"*, and *"if many enemies surround it, that effectively closes
 * it"*. So a hex held by a KNOWN enemy formation is closed, and each known enemy ground formation
 * next to a hex adds [ENEMY_AURA_COST] to entering it -- one enemy is a detour, three around a
 * pocket price every way out beyond reach. Only enemies the side can see count (owner: *"the
 * player sees the supply will be smaller, and goes looking for the enemy"*): a hidden unit
 * interdicts once it is found, and the overlay cannot be used to find it.
 *
 * **The result.** Up to [FULL_ACCESS_COST] the route costs nothing; past it every point costs
 * [FADE_PERCENT_PER_COST]% of the refill, down to an emergency [EMERGENCY_PERCENT]% that a cut-off
 * formation always keeps -- there is no hard-zero pocket in this first version. `SupplyRules` takes
 * the LOWER of this and the existing local factor (terrain, road, ground, adjacent enemies), so the
 * two do not multiply into an accidental zero. Ammunition and fuel only: replacements, aircraft,
 * ships and depot refills keep their own rules.
 *
 * These numbers are a first proposal for play-testing, not balance that has been tuned.
 */
internal object RegionalSupply {
    const val FULL_ACCESS_COST = 6
    const val FADE_PERCENT_PER_COST = 8
    const val EMERGENCY_PERCENT = 20
    const val CRAWL_COST = 5
    private const val PERCENT = 100

    /** A [costField] entry with no source within [MAX_USEFUL_COST]. */
    const val NO_ROUTE = Int.MAX_VALUE

    /** Beyond this route cost only the emergency floor is left, so the search stops there. */
    const val MAX_USEFUL_COST: Int = FULL_ACCESS_COST + (PERCENT - EMERGENCY_PERCENT) / FADE_PERCENT_PER_COST

    /** The movement-table row a supply column moves on. */
    private val STEP_COST_ROW = MovMethod.WHEELED.value
    private const val ROAD_COLUMN = 17
    private const val STOP = 254
    private const val IMPASSABLE = 255

    fun enabled(): Boolean = ActiveRuleset.flag(RuleKey.REGIONAL_SUPPLY, false)

    /**
     * How much of a refill reaches [unit]: [percent] of it, over a route costing [routeCost]
     * (null when no source is within reach, i.e. only the emergency floor arrives).
     */
    data class Access(
        val percent: Int,
        val routeCost: Int?,
    )

    fun access(
        map: GameMap,
        unit: GameUnit,
    ): Access {
        val cost = routeCost(map, unit)
        return Access(percentFor(cost), cost)
    }

    /** The share of a refill that survives a route of [cost]; null means no route. */
    fun percentFor(cost: Int?): Int =
        when {
            cost == null -> EMERGENCY_PERCENT
            cost <= FULL_ACCESS_COST -> PERCENT
            else -> (PERCENT - (cost - FULL_ACCESS_COST) * FADE_PERCENT_PER_COST).coerceAtLeast(EMERGENCY_PERCENT)
        }

    /**
     * The cheapest route cost from [unit] to one of its side's sources, or null when none is within
     * [MAX_USEFUL_COST]. A Dijkstra search outward from the formation that stops at the first
     * source it settles, so it touches only the neighbourhood that matters.
     */
    fun routeCost(
        map: GameMap,
        unit: GameUnit,
    ): Int? {
        val pos = unit.getPos()
        val side = unit.player?.side
        return if (pos == null || side == null) null else routeCostFrom(map, pos.row, pos.col, side)
    }

    /**
     * [routeCost] from the hex at ([row], [col]) for [side], with no formation needed there -- a
     * built depot asks it of its own hex (`rules/LogisticsReserves`).
     *
     * [roadOnly] restricts the route to road and railway edges ([RoadNetwork.connects], so blown
     * bridges and dead-end masks count) -- the logistics policy's "usable road connection" for a
     * built depot's first stocking. Both endpoints must then carry the layer themselves: the depot
     * hex has the first connected edge and the source hex the last, so standing NEXT to a road is
     * no connection. Known enemies close and surcharge it exactly as they do any route.
     */
    @Suppress("LongParameterList")
    fun routeCostFrom(
        map: GameMap,
        row: Int,
        col: Int,
        side: Int,
        roadOnly: Boolean = false,
    ): Int? {
        val grid = map.map ?: return null
        val interdiction = SupplyInterdiction.forSide(map, side)
        val best = HashMap<Int, Int>()
        val queue = MinQueue()
        val start = cellKey(map, row, col)
        best[start] = 0
        queue.push(0, start)
        var found: Int? = null
        while (found == null && queue.isNotEmpty()) {
            val (cost, cell) = queue.pop()
            if (cost > (best[cell] ?: Int.MAX_VALUE) || cost > MAX_USEFUL_COST) continue
            val r = cell / map.cols
            val c = cell % map.cols
            if (isSource(map, grid[r][c], side)) {
                found = cost
            } else {
                relax(map, interdiction, r, c, cost, best, queue, roadOnly)
            }
        }
        return found
    }

    /**
     * [routeCost] for every hex at once, as seen by [side]: entry `row * cols + col` is the cost a
     * ground formation of [side] standing there would pay to reach its nearest source, or
     * [NO_ROUTE] when none is within [MAX_USEFUL_COST]. The map overlay's field
     * (`ui/SupplyAreaOverlay`).
     *
     * The same search run backwards: one Dijkstra seeded at every source, where stepping from a hex
     * to its neighbour charges what [routeCost] charges for entering that hex, priced by the same
     * [stepCost] against the same known enemies. A formation's own hex is free and the hex it
     * enters next is paid for, so the two agree hex for hex (`RegionalSupplyTest` pins that); this
     * one touches each hex once instead of searching again per formation.
     */
    fun costField(
        map: GameMap,
        side: Int,
    ): IntArray {
        if (map.map == null) return IntArray(0)
        val field = IntArray(map.rows * map.cols) { NO_ROUTE }
        val interdiction = SupplyInterdiction.forSide(map, side)
        val queue = MinQueue()
        sourceCells(map, side).forEach { cell ->
            field[cell] = 0
            queue.push(0, cell)
        }
        while (queue.isNotEmpty()) {
            val (cost, cell) = queue.pop()
            val row = cell / map.cols
            val col = cell % map.cols
            // A hex a column cannot enter, or a known enemy holds, carries nothing onwards; a
            // formation standing on it still has its own value. Entry is priced per EDGE (the road
            // may run in from one side only), so each neighbour pays its own way in.
            val settled = cost <= field[cell] && cell !in interdiction.blocked
            if (settled) {
                HexGeometry.getAdjacent(row, col).forEach { from ->
                    val inside = from.row in 0 until map.rows && from.col in 0 until map.cols
                    val fromKey = cellKey(map, from.row, from.col)
                    val step = if (inside) entryCost(map, from.row, from.col, row, col, interdiction) else null
                    val total = step?.let { cost + it }
                    if (total != null && total <= MAX_USEFUL_COST && total < field[fromKey]) {
                        field[fromKey] = total
                        queue.push(total, fromKey)
                    }
                }
            }
        }
        return field
    }

    /** Every hex that feeds [side] ([isSource]), as `row * cols + col` keys. */
    private fun sourceCells(
        map: GameMap,
        side: Int,
    ): List<Int> {
        val grid = map.map ?: return emptyList()
        return (0 until map.rows * map.cols).filter { cell ->
            isSource(map, grid[cell / map.cols][cell % map.cols], side)
        }
    }

    @Suppress("LongParameterList")
    private fun relax(
        map: GameMap,
        interdiction: SupplyInterdiction.Interdiction,
        row: Int,
        col: Int,
        cost: Int,
        best: HashMap<Int, Int>,
        queue: MinQueue,
        roadOnly: Boolean = false,
    ) {
        HexGeometry.getAdjacent(row, col).forEach { next ->
            val nextKey = cellKey(map, next.row, next.col)
            val step = entryCost(map, row, col, next.row, next.col, interdiction)
            val onRoad = !roadOnly || roadEdge(map, row, col, next.row, next.col)
            if (step != null && onRoad && nextKey !in interdiction.blocked) {
                val total = cost + step
                if (total < (best[nextKey] ?: Int.MAX_VALUE)) {
                    best[nextKey] = total
                    queue.push(total, nextKey)
                }
            }
        }
    }

    /** What a supply column pays to enter [hex] with [enemyCost] of interdiction on it
     *  ([enemySurcharge]), or null when it cannot. [byRoad] is whether a road or railway carries
     *  it across the edge it enters by. */
    private fun stepCost(
        hex: Hex,
        enemyCost: Int,
        byRoad: Boolean,
    ): Int? {
        val column = if (byRoad) ROAD_COLUMN else hex.terrain
        val raw = movTable.getOrNull(STEP_COST_ROW)?.getOrNull(column) ?: IMPASSABLE
        val terrainCost =
            when {
                raw >= IMPASSABLE -> return null
                raw >= STOP -> CRAWL_COST
                else -> raw
            }
        return terrainCost + enemyCost
    }

    /**
     * What a supply column pays to step from ([fromRow], [fromCol]) into the neighbouring
     * ([toRow], [toCol]), or null when it cannot -- shared by [routeCost] and [costField], and by
     * tests that price a path by hand. Under the logistics policy's version 2 the road price
     * needs a road or railway running across that edge ([RoadNetwork.connects]); before it, any
     * road or rail bit in the entered hex was enough, which older saves keep.
     */
    @Suppress("LongParameterList")
    internal fun entryCost(
        map: GameMap,
        fromRow: Int,
        fromCol: Int,
        toRow: Int,
        toCol: Int,
        interdiction: SupplyInterdiction.Interdiction,
    ): Int? {
        val to = map.map?.getOrNull(toRow)?.getOrNull(toCol)
        val from = map.map?.getOrNull(fromRow)?.getOrNull(fromCol)
        return if (to == null || from == null) {
            null
        } else {
            val byRoad =
                if (interdiction.roadEdges) {
                    RoadNetwork.connects(from, fromRow, fromCol, to, toRow, toCol)
                } else {
                    to.road != RoadType.NONE.value || to.rail != RoadType.NONE.value
                }
            stepCost(to, interdiction.surcharge[cellKey(map, toRow, toCol)], byRoad)
        }
    }

    /** Whether [hex] feeds [side]'s supply: a working city or port it owns, or a station it owns
     *  or holds -- and, under the logistics policy, one that has finished preparing after its
     *  capture or occupation ([SupplyPreparation]; [ignorePreparation] asks without that term).
     *  Under the policy's version 4 a friendly airfield with an open air corridor too ([AirSupply]). */
    fun isSource(
        map: GameMap,
        hex: Hex,
        side: Int,
        ignorePreparation: Boolean = false,
    ): Boolean =
        isGroundSupplySource(map, hex, side, ignorePreparation) ||
            AirSupply.isAirSource(map, hex, side, ignorePreparation)

    /** A small binary min-heap of (cost, cell) pairs. */
    private class MinQueue {
        private val costs = ArrayList<Int>()
        private val cells = ArrayList<Int>()

        fun isNotEmpty(): Boolean = costs.isNotEmpty()

        fun push(
            cost: Int,
            cell: Int,
        ) {
            costs.add(cost)
            cells.add(cell)
            var i = costs.lastIndex
            while (i > 0) {
                val parent = (i - 1) / 2
                if (costs[parent] <= costs[i]) break
                swap(i, parent)
                i = parent
            }
        }

        fun pop(): Pair<Int, Int> {
            val top = costs[0] to cells[0]
            val lastCost = costs.removeAt(costs.lastIndex)
            val lastCell = cells.removeAt(cells.lastIndex)
            if (costs.isNotEmpty()) {
                costs[0] = lastCost
                cells[0] = lastCell
                siftDown()
            }
            return top
        }

        private fun siftDown() {
            var i = 0
            while (true) {
                val left = 2 * i + 1
                val right = left + 1
                var smallest = i
                if (left < costs.size && costs[left] < costs[smallest]) smallest = left
                if (right < costs.size && costs[right] < costs[smallest]) smallest = right
                if (smallest == i) return
                swap(i, smallest)
                i = smallest
            }
        }

        private fun swap(
            a: Int,
            b: Int,
        ) {
            val c = costs[a]
            costs[a] = costs[b]
            costs[b] = c
            val d = cells[a]
            cells[a] = cells[b]
            cells[b] = d
        }
    }
}

/** `row * cols + col`: the cell key every supply field and search uses. */
internal fun cellKey(
    map: GameMap,
    row: Int,
    col: Int,
): Int = row * map.cols + col

/** Whether a road or railway runs across the edge between two neighbouring hexes. */
private fun roadEdge(
    map: GameMap,
    fromRow: Int,
    fromCol: Int,
    toRow: Int,
    toCol: Int,
): Boolean {
    val from = map.map?.getOrNull(fromRow)?.getOrNull(fromCol)
    val to = map.map?.getOrNull(toRow)?.getOrNull(toCol)
    return from != null && to != null && RoadNetwork.connects(from, fromRow, fromCol, to, toRow, toCol)
}

/** [RegionalSupply.isSource] without airfields: a city, port or station -- what an air corridor can end at. */
internal fun isGroundSupplySource(
    map: GameMap,
    hex: Hex,
    side: Int,
    ignorePreparation: Boolean = false,
): Boolean {
    val owned = hex.owner != -1 && map.getPlayer(hex.owner).side == side
    val portsSupply = map.ruleContext.portsSupply
    val held = hex.unit?.player?.side == side
    val feeds =
        when {
            hex.isWorking(TerrainType.CITY.value) -> owned
            hex.isWorking(TerrainType.PORT.value) -> owned && portsSupply
            hex.station -> owned || (hex.owner == -1 && held)
            else -> false
        }
    return feeds && (ignorePreparation || SupplyPreparation.operational(hex, side))
}
