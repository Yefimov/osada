package org.osada.rules

import kotlin.math.roundToInt

/**
 * How much of one stock a resupply restores (supply review 2026-10-16).
 *
 * The action is offered when ANY of a unit's four stocks -- its ammunition and fuel, its organic
 * transport's ammunition and fuel -- is short ([SupplyRules.needsSupply]), so each stock is judged on
 * its own here: a full stock gains nothing, a short one never gains past its capacity, and a stock
 * authored or saved above capacity is neither topped up nor cut. Beside [SupplyRules], which is at
 * its function budget.
 */
object SupplyGain {
    /** The room left below [capacity]; zero for a stock at or above it. */
    fun deficit(
        capacity: Int,
        current: Int,
    ): Int = (capacity - current).coerceAtLeast(0)

    /** A main-unit gain: PM's minimum of one point for a stock that is actually short, never more
     *  than the shortfall, nothing for a full one. */
    fun mainGain(
        needed: Int,
        modifier: Double,
    ): Int =
        if (needed <= 0) {
            0
        } else {
            kotlin.math
                .max(1.0, needed * modifier)
                .roundToInt()
                .coerceAtMost(needed)
        }

    /** A transport gain: rounded as-is, with no minimum (PM's), never more than the shortfall. */
    fun transportGain(
        needed: Int,
        modifier: Double,
    ): Int = (needed * modifier).roundToInt().coerceIn(0, needed.coerceAtLeast(0))
}
