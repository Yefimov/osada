package org.osada.model

/**
 * The authored rules a calculation over a [GameMap] reads, taken from the map rather than from the
 * globally active game (antipattern review 2026-10-16, finding 3). `RegionalSupply.isSource` used to
 * read ownership from the map it was handed and the port rule from `GameHolder`'s scenario, so the
 * same map answered differently depending on which battle happened to be active.
 *
 * A read-through VIEW of the scenario that owns the map, never a copy: the scenario's authored
 * options (`scenario.options`, `AuthoredScenarioOptions`) stay the one serialized, editable
 * authority, so loading, restoring, back-filling and `Scenario.copy` need no second step to keep it
 * in step. `Scenario.map`'s setter attaches it; a bare map in a test reads [DEFAULT].
 */
internal interface MapRuleContext {
    /** OG's `portsnosupply` inverted: whether a working port is a supply source. */
    val portsSupply: Boolean

    companion object {
        /** No authored switches: every one reads as permitted, as an unreadable source does. */
        val DEFAULT: MapRuleContext =
            object : MapRuleContext {
                override val portsSupply = true
            }
    }
}
