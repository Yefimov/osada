package org.osada.rules

import org.osada.RoadType
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Hex
import org.osada.rules.ruleset.ActiveRuleset
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import kotlin.math.roundToInt

/**
 * **The OSADA logistics policy** ([RuleKey.LOGISTICS_POLICY]), trial 1 -- the owner's decisions of
 * 2026-10-21 on `build/reports/supply-economy-2026-10-17/recommendations.md`. Not Open General's:
 * Author's Vision keeps OG's depot, and every number here is a trial value, not tuned balance.
 *
 * It refines [RegionalSupply] (and is inert without it) in three ways:
 *
 * - **Delivery ceiling.** Ground resupply is `min(local efficiency, regional access, ceiling)`,
 *   where the ceiling is [FACILITY_CEILING] on an operational supply facility of the unit's side
 *   ([RegionalSupply.isSource]), [ROAD_FIELD_CEILING] in the field on a road or railway and
 *   [FIELD_CEILING] in the field off them. It applies even with full regional access, beside a city
 *   included: standing next to a city is not standing in its supply facility. Road pricing is the
 *   existing "any road or rail bit in the entered hex" -- strict road-edge continuity is NOT checked
 *   in this trial (`RegionalSupply.stepCost`).
 * - **Connected depots.** A depot works only while it has a route to an operational source of its
 *   side ([depotConnected]). A connected depot lifts the field ceiling and the local terrain/enemy
 *   factor for its neighbours (OG's depot terms), and keeps OG's "may resupply after moving or
 *   firing" -- but the recipient's own regional access, which carries the policy's enemy
 *   interdiction, still caps the refill. A cut-off depot gives no special help at all: ordinary
 *   resupply applies. No reserve stock is kept or saved in this trial.
 * - **Source preparation.** A captured source works from the capturing player's next turn start
 *   ([SupplyPreparation]).
 *
 * Preview and execution share [deliveryPercent]: `SupplyRules.computeResupplyValue` multiplies by
 * it, and `SupplyContextRules` reports the same number.
 */
internal object LogisticsPolicy {
    /** [RuleKey.LOGISTICS_POLICY]'s first version, the 2026-10-21 trial. */
    const val TRIAL_ONE = LogisticsPolicyVersions.TRIAL_ONE

    const val FACILITY_CEILING = 100
    const val ROAD_FIELD_CEILING = 85
    const val FIELD_CEILING = 70

    /** The resolved policy version; 0 means none. */
    fun version(): Int = ActiveRuleset.intKey(RuleKey.LOGISTICS_POLICY, 0)

    /** Whether trial 1 (or a later version) runs. Requires regional supply, whose route it refines. */
    fun enabled(): Boolean = version() >= TRIAL_ONE && RegionalSupply.enabled()

    /** Version 2: enemy interdiction fades over three hexes instead of touching only the next one
     *  (`SupplyInterdiction.enemySurcharge`). */
    fun interdictionGradient(): Boolean =
        version() >= LogisticsPolicyVersions.INTERDICTION_GRADIENT && RegionalSupply.enabled()

    /** The delivery ceiling for a ground formation of [side] standing on [hex]. */
    fun ceiling(
        map: GameMap,
        hex: Hex,
        side: Int,
    ): Int =
        when {
            RegionalSupply.isSource(map, hex, side) -> FACILITY_CEILING
            hex.road != RoadType.NONE.value || hex.rail != RoadType.NONE.value -> ROAD_FIELD_CEILING
            else -> FIELD_CEILING
        }

    /**
     * The share of a refill that arrives, in percent (unrounded, so the gain rounds once).
     *
     * [localPercent] is the existing terrain/road/ground/adjacent-enemy factor, [accessPercent] the
     * regional route share, [ceiling] from [ceiling]. Beside a connected depot ([depotAssisted]) the
     * local factor and the ceiling are lifted and only the route's share remains.
     */
    fun deliveryPercent(
        localPercent: Double,
        accessPercent: Int,
        ceiling: Int,
        depotAssisted: Boolean,
    ): Double =
        if (depotAssisted) {
            accessPercent.toDouble()
        } else {
            minOf(localPercent, accessPercent.toDouble(), ceiling.toDouble())
        }

    /**
     * Whether a friendly depot beside [pos] is cut off, so a formation there gets no depot help --
     * the Supply block says so rather than leaving the player to wonder why the wagon did nothing.
     */
    fun cutOffDepotBeside(
        map: GameMap,
        pos: Cell,
        side: Int,
    ): Boolean =
        HexGeometry.getAdjacent(pos.row, pos.col).any { cell ->
            val depot =
                map.map
                    ?.getOrNull(cell.row)
                    ?.getOrNull(cell.col)
                    ?.unit
                    ?.takeIf { !it.destroyed && it.player?.side == side && DepotSupply.isDepot(it) }
            depot != null && !depotConnected(map, depot)
        }

    /** The policy's terms for one hex, for the Supply block ([SupplyContextRules.groundContext]). */
    internal class Terms(
        val ceiling: Int,
        val depotCutOff: Boolean,
        val preparing: SupplyPreparation.Preparing?,
        /** Version 3: a friendly depot alongside is empty ([LogisticsReserves.emptyDepotAt]). */
        val depotEmpty: Boolean = false,
        /** Version 4: this hex is a friendly airfield whose air corridor enemy flak has closed. */
        val airCorridorBlocked: Boolean = false,
        /** Version 4: replacements bought here cost this percent less, or 0. */
        val replacementDiscount: Int = 0,
    )

    /** [Terms] for a ground formation of [side] on [hex] at [pos]. */
    fun terms(
        map: GameMap,
        hex: Hex,
        pos: Cell,
        side: Int,
    ): Terms =
        if (LogisticsReserves.enabled()) {
            // Version 3: connection no longer decides whether a depot helps -- its stock does.
            val ceiling = ceiling(map, hex, side)
            Terms(
                ceiling,
                false,
                SupplyPreparation.preparing(map, hex, side),
                LogisticsReserves.emptyDepotAt(map, pos.row, pos.col, side),
                ceiling < FACILITY_CEILING && AirSupply.corridorBlockedAt(map, hex, side),
                if (AirSupply.enabled() && ceiling >= FACILITY_CEILING) FacilityReplacements.DISCOUNT_PERCENT else 0,
            )
        } else {
            Terms(
                ceiling(map, hex, side),
                cutOffDepotBeside(map, pos, side),
                SupplyPreparation.preparing(map, hex, side),
            )
        }

    /** [terms] where [unit] stands at [pos], or null when the policy is off. */
    fun unitTerms(
        map: GameMap,
        unit: GameUnit,
        pos: Cell,
    ): Terms? {
        val hex = unit.getHex()
        val side = unit.player?.side
        return if (enabled() && hex != null && side != null) terms(map, hex, pos, side) else null
    }

    /**
     * The policy's share of a refill for [unit], in percent: the one calculation that
     * `SupplyRules.computeResupplyValue` applies and `SupplyContextRules.getSupplyContext` reports,
     * from the same local terms ([adjacentEnemies] and the unit's hex); [fromDepot] that a connected
     * depot is alongside.
     */
    fun delivery(
        map: GameMap,
        unit: GameUnit,
        adjacentEnemies: Int,
        fromDepot: Boolean,
    ): Double {
        val hex = unit.getHex()
        val side = unit.player?.side
        val ceiling = if (hex != null && side != null) ceiling(map, hex, side) else FIELD_CEILING
        return deliveryPercent(
            SupplyContextRules.localPercent(hex, adjacentEnemies),
            RegionalSupply.access(map, unit).percent,
            ceiling,
            fromDepot,
        )
    }

    /** A connected depot alongside: the route's share, with the local terms and the ceiling lifted. */
    fun depotContext(
        access: RegionalSupply.Access,
        preparing: SupplyPreparation.Preparing?,
    ): SupplyContext =
        SupplyContext(
            efficiencyPercent = deliveryPercent(PERCENT, access.percent, FACILITY_CEILING, true).roundToInt(),
            source = SupplySource.DEPOT,
            regionalPercent = access.percent,
            regionalRouteCost = access.routeCost,
            deliveryCeiling = FACILITY_CEILING,
            preparing = preparing,
        )

    private const val PERCENT = 100.0

    /** Whether [depot] has a route to an operational source of its own side. */
    fun depotConnected(
        map: GameMap,
        depot: GameUnit,
    ): Boolean = RegionalSupply.routeCost(map, depot) != null
}

/** A source on [unit]'s own hex that is still preparing, for the depot explanation. */
internal fun preparingUnder(
    map: GameMap,
    unit: GameUnit,
): SupplyPreparation.Preparing? {
    val hex = unit.getHex()
    val side = unit.player?.side
    return if (hex != null && side != null) SupplyPreparation.preparing(map, hex, side) else null
}
