package org.osada.campaign

import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.Transport

/**
 * What a campaign effect may change of [player]'s army, taken before it runs so a failure halfway
 * can be undone (`CampaignEffectApplier`): prestige, which formations are on the core roster, each
 * formation's experience, strength, ammunition and fuel, and its transport with that transport's
 * own ammunition and fuel (`refillAmmoFuel` tops up both, so AutoRefit writes both). That is every
 * field the player effects write. A field an effect starts writing in future belongs here too, or
 * a failed effect retried later can apply its first half twice.
 *
 * A granted formation is the roster entry itself, so restoring the roster drops it. The hero
 * roster's record of its formation id ([Player.addCoreUnit]) is not undone; the retried grant mints
 * a new formation, and an orphaned id is inert.
 */
internal class CoreArmySnapshot(
    private val player: Player,
) {
    /** One formation as it was, read at construction. */
    private class UnitState(
        private val unit: GameUnit,
    ) {
        private val experience = unit.experience
        private val strength = unit.strength
        private val ammo = unit.ammo
        private val fuel = unit.fuel
        private val transport: Transport? = unit.transport
        private val transportAmmo = transport?.ammo ?: 0
        private val transportFuel = transport?.fuel ?: 0

        fun restore() {
            unit.experience = experience
            unit.strength = strength
            unit.ammo = ammo
            unit.fuel = fuel
            unit.transport = transport
            transport?.ammo = transportAmmo
            transport?.fuel = transportFuel
        }
    }

    private val prestige = player.prestige
    private val roster = player.getCoreUnitList()
    private val units = roster.map(::UnitState)

    fun restore() {
        player.prestige = prestige
        player.setCoreUnitList(roster)
        units.forEach { it.restore() }
    }
}
