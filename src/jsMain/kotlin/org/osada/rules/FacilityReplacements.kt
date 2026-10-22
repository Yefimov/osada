package org.osada.rules

import org.osada.GameHolder
import org.osada.model.GameMap
import org.osada.model.GameUnit

/**
 * The logistics policy's version 4 facility discount (owner, 2026-10-22: *"a discount on paid
 * replacements"*). A ground formation standing on an operational supply facility of its side
 * ([RegionalSupply.isSource] -- a city, port, station or airfield) buys replacements at
 * [PRICE_PERCENT] of the usual price, rounded up and never below 1. Ammunition and fuel are free
 * anyway, so the facility's advantage is cheaper strength. Off the map (a reserve refit) and under
 * any earlier version the price is unchanged. `CostCalculator.reinforceCostPerStrength` and
 * `GreenReplacements.costPerStrength` both pass through [cost], so the action's preview and its
 * bill agree. Trial value.
 */
internal object FacilityReplacements {
    const val PRICE_PERCENT = 80
    private const val PERCENT = 100
    const val DISCOUNT_PERCENT = PERCENT - PRICE_PERCENT

    /** [price] per strength point, discounted when [unit] stands on a working supply facility. */
    fun cost(
        unit: GameUnit,
        price: Int,
        map: GameMap? = GameHolder.instance?.scenario?.map,
    ): Int =
        if (price > 0 && map != null && onFacility(map, unit)) {
            ((price * PRICE_PERCENT + PERCENT - 1) / PERCENT).coerceAtLeast(1)
        } else {
            price
        }

    /** Whether [unit] is a ground formation on an operational supply facility of its side. */
    fun onFacility(
        map: GameMap,
        unit: GameUnit,
    ): Boolean {
        val hex = unit.getHex()
        val side = unit.player?.side
        return AirSupply.enabled() &&
            hex != null &&
            side != null &&
            !unit.destroyed &&
            UnitPredicates.isGround(unit) &&
            RegionalSupply.isSource(map, hex, side)
    }
}
