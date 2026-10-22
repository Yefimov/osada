package org.osada.rules

import org.osada.GameHolder
import org.osada.GroundCondition
import org.osada.RoadType
import org.osada.TerrainType
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Hex
import org.osada.model.TerrainEx
import kotlin.math.roundToInt

/** Where the supply actually comes from. Decides which factors can participate at all: an
 *  aircraft on an airfield and a ship at sea resupply at a flat rate with no terrain term. */
enum class SupplySource {
    /** Aircraft rearming at an airfield or carrier. */
    AIRFIELD_CARRIER,

    /** Naval unit supplied at sea. */
    NAVAL,

    /** Ground unit supplied from the hex it stands on. */
    GROUND,

    /** Supplied by an adjacent friendly Depot (`rules/DepotSupply`): full rate, with neither the
     *  terrain factor nor enemy pressure applied. Resupply only; reinforcement is unaffected. */
    DEPOT,

    /** The unit has no map position, so nothing can be computed. */
    NONE,
}

/**
 * The exact, already-resolved terms behind one manual supply/reinforcement efficiency, so the
 * UI can name the factors that participated instead of parsing an English label or reciting a
 * hard-coded PM table (`docs/design/action-affordances-and-objectives.md` §4).
 *
 * [efficiencyPercent] is what the rules apply; every other field explains it. The terrain terms
 * are absent for air/naval supply and for a unit with no position.
 */
data class SupplyContext(
    val efficiencyPercent: Int,
    val source: SupplySource,
    val terrain: Int = -1,
    val terrainFactor: TerrainEx.SupplyFactorBreakdown? = null,
    val groundCondition: Int = GroundCondition.DRY.value,
    val adjacentEnemies: Int = 0,
    val adjacentEnemyDivisor: Double = 1.0,
    /** Regional supply's share ([RegionalSupply]), or null when that rule does not apply here. */
    val regionalPercent: Int? = null,
    /** The route cost behind [regionalPercent]; null with the rule on means no source in reach. */
    val regionalRouteCost: Int? = null,
    /** The logistics policy's delivery ceiling here ([LogisticsPolicy.ceiling]); null when off. */
    val deliveryCeiling: Int? = null,
    /** A friendly depot alongside is cut off from every source, so it gives no help (policy only). */
    val depotCutOff: Boolean = false,
    /** This hex is a source of the side that is still preparing ([SupplyPreparation]). */
    val preparing: SupplyPreparation.Preparing? = null,
    /** The finite reserve that funds this delivery ([LogisticsReserves], policy version 3). */
    val reserve: ReserveTerms? = null,
    /** A friendly depot alongside has nothing left, so it gives no help (policy version 3). */
    val depotEmpty: Boolean = false,
    /** This friendly airfield's air corridor is closed by enemy air defence (policy version 4). */
    val airCorridorBlocked: Boolean = false,
    /** Replacements bought here cost this percent less, or 0 (policy version 4). */
    val replacementDiscount: Int = 0,
)

/**
 * The local supply-efficiency terms -- terrain factor, road/rail, ground condition and adjacent
 * enemy pressure -- resolved once and shared by [SupplyRules]' resupply/reinforce math and by the
 * UI that explains it. Split out of `SupplyRules` so the arithmetic and its explanation stay a
 * single source of truth.
 */
object SupplyContextRules {
    private const val LIGHT_ENEMY_SUPPLY_PENALTY = 1.5
    private const val HEAVY_ENEMY_SUPPLY_PENALTY = 3.0
    private const val PERCENT = 100

    /** City ground supply is the one source the UI names separately from plain field supply, so it
     *  needs a token of its own alongside the [SupplySource] names. */
    const val CITY_SUPPLY_TOKEN = "GROUND_CITY"

    /** Stable, language-independent token for [context], for storing in the turn report. */
    fun logToken(context: SupplyContext): String =
        if (context.source == SupplySource.GROUND && context.terrain == TerrainType.CITY.value) {
            CITY_SUPPLY_TOKEN
        } else {
            context.source.name
        }

    /** Count of adjacent enemy units around [pos], used by both supply-penalty calculations. */
    internal fun countAdjacentEnemies(
        map: GameMap,
        unit: GameUnit,
        pos: Cell,
    ): Int =
        HexGeometry.getAdjacent(pos.row, pos.col).count { cell ->
            val hex = map.map?.getOrNull(cell.row)?.getOrNull(cell.col)
            hex?.unit?.player?.side != unit.player?.side && hex?.unit != null
        }

    /** Terrain/adjacent-enemy penalty multiplier shared by resupply and reinforce math.
     *
     *  The terrain term is OG's own per-efile factor ([TerrainEx.supplyFactor]) rather than PM's
     *  flat off-city penalty -- for the four efiles with no `TerrainEx.txt`, and for any terrain id
     *  a shipped efile omits, [TerrainEx.supplyFactor] falls back to that exact flat number, so this
     *  is a strict extension, not a behaviour change, where OG data is absent
     *  (`docs/design/efile-driven-rules.md` §2.3). The enemy-pressure divisors are PM's
     *  own rule, with no OG equivalent, and are unaffected. */
    internal fun supplyPenaltyModifier(
        hex: Hex?,
        adjacentEnemies: Int,
    ): Double = terrainBreakdown(hex).totalPercent / PERCENT.toDouble() / adjacentEnemyDivisor(adjacentEnemies)

    /** Player-facing explanation of the exact local modifier used by manual supply/reinforcement.
     *  Every returned term is the one the rules just used -- the UI must never recompute or
     *  approximate them.
     *
     *  [reinforcement] selects the strength-replacement terms: a Depot lifts the terrain and enemy
     *  penalties for ammo/fuel only (`SupplyRules.getReinforceValue` never consults it), so a
     *  reinforcement preview must keep showing the local factors. */
    fun getSupplyContext(
        map: GameMap,
        unit: GameUnit,
        reinforcement: Boolean = false,
    ): SupplyContext =
        when {
            UnitPredicates.isAir(unit) -> SupplyContext(PERCENT, SupplySource.AIRFIELD_CARRIER)
            UnitPredicates.isSea(unit) -> SupplyContext(PERCENT, SupplySource.NAVAL)
            // The same `supplierFor` question `SupplyRules.computeResupplyValue` asks, so the
            // explanation names the source that actually produced the full refill.
            !reinforcement && unit.getPos() != null && depotAssists(map, unit) ->
                when {
                    LogisticsReserves.enabled() -> reserveContext(map, unit)
                    LogisticsPolicy.enabled() ->
                        LogisticsPolicy.depotContext(
                            RegionalSupply.access(map, unit),
                            preparingUnder(map, unit),
                        )
                    else -> SupplyContext(PERCENT, SupplySource.DEPOT)
                }
            else -> groundSupplyContext(map, unit, regional = !reinforcement && RegionalSupply.enabled())
        }

    /** A depot's finite reserve alongside ([LogisticsReserves]): up to a full refill, funded by its
     *  stock, with the stock, its connection and what this delivery would draw. */
    private fun reserveContext(
        map: GameMap,
        unit: GameUnit,
    ): SupplyContext {
        val holder = LogisticsReserves.supplierFor(map, unit)
        val side = unit.player?.side
        val plan = SupplyRules.resupplyPlan(map, unit)
        val terms =
            if (holder != null && side != null) {
                LogisticsReserves.terms(map, holder, side).copy(charge = plan.charge, wanted = plan.wanted)
            } else {
                null
            }
        val access = RegionalSupply.access(map, unit)
        return SupplyContext(
            efficiencyPercent = PERCENT,
            source = SupplySource.DEPOT,
            regionalPercent = access.percent,
            regionalRouteCost = access.routeCost,
            deliveryCeiling = LogisticsPolicy.FACILITY_CEILING,
            preparing = preparingUnder(map, unit),
            reserve = terms,
        )
    }

    private fun groundSupplyContext(
        map: GameMap,
        unit: GameUnit,
        regional: Boolean,
    ): SupplyContext {
        val pos = unit.getPos() ?: return SupplyContext(0, SupplySource.NONE)
        // Resupply only: replacements keep their local terms (`RegionalSupply`'s scope).
        val access = if (regional) RegionalSupply.access(map, unit) else null
        val logistics = if (regional) LogisticsPolicy.unitTerms(map, unit, pos) else null
        return groundContext(unit.getHex(), countAdjacentEnemies(map, unit, pos), access, logistics)
    }

    /** The existing local factor -- terrain, road or rail, ground and adjacent enemies -- in percent,
     *  unrounded: [supplyPenaltyModifier] times 100, for the logistics policy's minimum. */
    internal fun localPercent(
        hex: Hex?,
        adjacentEnemies: Int,
    ): Double = terrainBreakdown(hex).totalPercent / adjacentEnemyDivisor(adjacentEnemies)

    /**
     * The ground supply terms for a formation on [hex] with [adjacentEnemies] enemies alongside and,
     * under regional supply, the route [access]. Shared by a real formation's resupply explanation
     * and by the Supply map view (`rules/HexSupply`), which asks the same question of a hex with
     * no formation on it, counting only the enemies its side can see.
     */
    internal fun groundContext(
        hex: Hex?,
        adjacentEnemies: Int,
        access: RegionalSupply.Access?,
        logistics: LogisticsPolicy.Terms? = null,
    ): SupplyContext {
        val breakdown = terrainBreakdown(hex)
        val divisor = adjacentEnemyDivisor(adjacentEnemies)
        val local = (breakdown.totalPercent / divisor).roundToInt()
        val efficiency =
            when {
                access != null && logistics != null ->
                    LogisticsPolicy
                        .deliveryPercent(localPercent(hex, adjacentEnemies), access.percent, logistics.ceiling, false)
                        .roundToInt()
                access != null -> minOf(local, access.percent)
                else -> local
            }
        return SupplyContext(
            efficiencyPercent = efficiency,
            deliveryCeiling = logistics?.ceiling,
            depotCutOff = logistics?.depotCutOff == true,
            depotEmpty = logistics?.depotEmpty == true,
            airCorridorBlocked = logistics?.airCorridorBlocked == true,
            replacementDiscount = logistics?.replacementDiscount ?: 0,
            preparing = logistics?.preparing,
            regionalPercent = access?.percent,
            regionalRouteCost = access?.routeCost,
            source = SupplySource.GROUND,
            terrain = hex?.terrain ?: TerrainType.CLEAR.value,
            terrainFactor = breakdown,
            groundCondition = currentGroundCondition(),
            adjacentEnemies = adjacentEnemies,
            adjacentEnemyDivisor = divisor,
        )
    }

    private fun currentGroundCondition(): Int = GameHolder.instance?.scenario?.ground ?: GroundCondition.DRY.value

    /** PM's own enemy-pressure divisor; 1.0 when no enemy is adjacent. No OG equivalent. */
    private fun adjacentEnemyDivisor(adjacentEnemies: Int): Double =
        when {
            adjacentEnemies in 1..2 -> LIGHT_ENEMY_SUPPLY_PENALTY
            adjacentEnemies > 2 -> HEAVY_ENEMY_SUPPLY_PENALTY
            else -> 1.0
        }

    private fun terrainBreakdown(hex: Hex?): TerrainEx.SupplyFactorBreakdown =
        TerrainEx.supplyFactorBreakdown(
            hex?.terrain ?: TerrainType.CLEAR.value,
            hex?.road ?: RoadType.NONE.value,
            hex?.rail ?: RoadType.NONE.value,
            currentGroundCondition(),
        )
}
