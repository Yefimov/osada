package org.osada.ui

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.RoadType
import org.osada.model.GameMap
import org.osada.movTable
import org.osada.rules.RegionalSupply
import org.osada.uiSettings

/**
 * The sidebar's Supply toggle ([org.osada.UiSettings.supplyArea], key `Q`): shades the map by the
 * share of a refill that **regional supply** lets through to a ground formation of the viewing
 * side standing on each hex (`docs/design/regional-supply.md` §5a, built 2026-10-15).
 *
 * **One calculation.** The field is [RegionalSupply.costField], the per-formation route search run
 * once for the whole map, banded by [RegionalSupply.percentFor] -- the very numbers resupply caps
 * with. It shows *availability*, not the refill: the actual refill is the lower of this and the
 * hex's local factor (terrain, ground, adjacent enemies), and a friendly depot alongside restores it
 * to full. The legend says so and quotes both for a selected formation ([SupplyAreaLegend]).
 *
 * **Fog.** Only enemies the viewing side can see interdict ([RegionalSupply.knownEnemyCells]), and
 * a hex a known enemy holds is left unshaded, so the shading reveals nothing the sprites do not.
 *
 * **Refresh and cost.** Rebuilt only when its inputs change: a per-hex signature of exactly what
 * the search reads (terrain, rubble, road/rail presence, ownership, stations and who holds them),
 * the known-enemy cells, the viewing side, the ground-condition movement table and the port
 * policy. Comparing that is one pass over the grid per frame; the search runs again only after a
 * move, capture, sighting, demolition, repair or weather change actually altered an input.
 * [Field.revision] tells [MapRenderer] when to repaint the whole map instead of the moved square.
 *
 * Only while [RegionalSupply.enabled]: with the rule off there is no regional share to show, and
 * the button is hidden ([SupplyAreaLegend.sync]). UI state only -- never part of the rules, never
 * sent to a peer.
 */
internal object SupplyAreaOverlay {
    /** Bands of the regional share, darkest last. */
    enum class Band {
        /** Within the free distance: the full refill gets through. */
        FULL,

        /** A longer or contested route: [REDUCED_FLOOR]% or more. */
        REDUCED,

        /** A long way round: less than [REDUCED_FLOOR]%, above the emergency floor. */
        LOW,

        /** No source within reach, or the route is so dear only the emergency floor arrives. */
        CUT,
    }

    const val REDUCED_FLOOR = 60
    private const val FULL_PERCENT = 100

    /** The banded field for one map and side; [bands] is indexed `row * cols + col`, null where
     *  nothing is shaded (water no formation can stand on, a hex a known enemy holds). */
    class Field(
        val bands: Array<Band?>,
        val revision: Int,
    )

    private var cachedMap: GameMap? = null
    private var cachedTable: List<List<Int>>? = null
    private var cachedSignature: IntArray? = null
    private var cached: Field? = null
    private var revisions = 0

    fun band(percent: Int): Band =
        when {
            percent >= FULL_PERCENT -> Band.FULL
            percent >= REDUCED_FLOOR -> Band.REDUCED
            percent > RegionalSupply.EMERGENCY_PERCENT -> Band.LOW
            else -> Band.CUT
        }

    /** Whether the overlay is to be drawn at all: the toggle is on and the rule is in play. */
    fun active(): Boolean = uiSettings.supplyArea && RegionalSupply.enabled()

    /** The field to draw for [map] as [side] sees it, or null while the overlay is not [active].
     *  Cached; see the class comment for what invalidates it. */
    fun current(
        map: GameMap,
        side: Int,
    ): Field? {
        if (!active() || map.map == null || map.rows * map.cols <= 0) return null
        val signature = signature(map, side)
        return cached?.takeIf { fresh(map, signature) } ?: rebuild(map, side, signature)
    }

    private fun fresh(
        map: GameMap,
        signature: IntArray,
    ): Boolean = cachedMap === map && cachedTable === movTable && cachedSignature?.contentEquals(signature) == true

    private fun rebuild(
        map: GameMap,
        side: Int,
        signature: IntArray,
    ): Field {
        revisions += 1
        val built = Field(compute(map, side), revisions)
        cachedMap = map
        cachedTable = movTable
        cachedSignature = signature
        cached = built
        return built
    }

    /** [RegionalSupply.costField] banded per hex, uncached. */
    fun compute(
        map: GameMap,
        side: Int,
    ): Array<Band?> {
        val grid = map.map ?: return emptyArray()
        val costs = RegionalSupply.costField(map, side)
        val enemies = RegionalSupply.knownEnemyCells(map, side)
        val legRow = movTable.getOrNull(MovMethod.LEG.value)
        return Array(map.rows * map.cols) { cell ->
            val hex = grid[cell / map.cols][cell % map.cols]
            val standable = (legRow?.getOrNull(hex.terrain) ?: 0) < IMPASSABLE
            if (!standable || cell in enemies) {
                null
            } else {
                val cost = costs[cell].takeIf { it != RegionalSupply.NO_ROUTE }
                band(RegionalSupply.percentFor(cost))
            }
        }
    }

    /** Everything [RegionalSupply.costField] reads, flattened: one int per hex, then the side, the
     *  port policy and the known-enemy cells. Exact, not a hash, so a change cannot be missed. */
    private fun signature(
        map: GameMap,
        side: Int,
    ): IntArray {
        val grid = map.map ?: return IntArray(0)
        val enemies = RegionalSupply.knownEnemyCells(map, side).sorted()
        val hexes = map.rows * map.cols
        val out = IntArray(hexes + 2 + enemies.size)
        for (cell in 0 until hexes) {
            val hex = grid[cell / map.cols][cell % map.cols]
            val roadOrRail = hex.road != RoadType.NONE.value || hex.rail != RoadType.NONE.value
            val holder = if (hex.station) (hex.unit?.player?.side ?: -1) + 1 else 0
            out[cell] = hex.terrain or
                (if (roadOrRail) ROAD_BIT else 0) or
                (if (hex.rubble) RUBBLE_BIT else 0) or
                (if (hex.station) STATION_BIT else 0) or
                ((hex.owner + 1) shl OWNER_SHIFT) or
                (holder shl HOLDER_SHIFT)
        }
        out[hexes] = side
        out[hexes + 1] = if (GameHolder.instance?.scenario?.portsNoSupply == true) 1 else 0
        enemies.forEachIndexed { i, cell -> out[hexes + 2 + i] = cell }
        return out
    }

    /** The sidebar's Supply toggle. Independent of Air/Artillery/Range: a flat wash under their
     *  hatching, so it needs no exclusivity rule ([setMapLayerMode]). */
    fun toggle(ui: UI) {
        if (!RegionalSupply.enabled()) return
        uiSettings.supplyArea = !uiSettings.supplyArea
        SupplyAreaLegend.sync(ui.game.scenario?.map)
        ui.render.render()
    }

    private const val IMPASSABLE = 255
    private const val ROAD_BIT = 1 shl 5
    private const val RUBBLE_BIT = 1 shl 6
    private const val STATION_BIT = 1 shl 7
    private const val OWNER_SHIFT = 8
    private const val HOLDER_SHIFT = 20
}
