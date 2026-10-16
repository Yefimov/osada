package org.osada.campaign

import org.osada.GameHolder
import org.osada.UNIT_MAX_EXPERIENCE
import org.osada.model.Equipment
import org.osada.model.Player
import org.osada.model.acquireUnit
import org.osada.model.awardPrestige
import org.osada.rules.CampaignAutoRefit

/**
 * What applying one effect came to. Only [Applied] and [Skipped] consume the effect's id; a
 * [Failed] effect changed nothing -- [CampaignEffectApplier] rolls back what it had begun -- and
 * stays owed (antipattern review 2026-10-16, finding 2).
 */
internal sealed class EffectOutcome {
    abstract val effect: CampaignEffect

    class Applied(
        override val effect: CampaignEffect,
    ) : EffectOutcome()

    /** Deliberately consumed without changing anything: a dead reference, or no player to change. */
    class Skipped(
        override val effect: CampaignEffect,
        val reason: String,
    ) : EffectOutcome()

    class Failed(
        override val effect: CampaignEffect,
        val error: Throwable,
    ) : EffectOutcome()
}

internal fun List<EffectOutcome>.appliedIds(): List<String> =
    filterIsInstance<EffectOutcome.Applied>().map { it.effect.id }

/**
 * Applies typed campaign effects to real game objects.
 *
 * Idempotency is enforced HERE and nowhere else: an effect whose id the ledger already holds is a
 * no-op regardless of how it was reached (briefing reopened, dialogue reviewed, save restored,
 * double-click, transition fired twice), and nothing is returned for it.
 *
 * Missing references fail safe. A [CampaignEffect.GrantUnit] naming an eqid that is absent from
 * the active equipment file is skipped with a warning and — importantly — is still marked
 * applied, so a broken reference cannot re-warn on every reload.
 *
 * An unexpected exception is different: the effect is NOT marked applied, whatever it had already
 * changed of the player's army is restored ([CoreArmySnapshot]), and it is reported as
 * [EffectOutcome.Failed] for `CampaignNarrative` to keep owed. One effect is atomic; a list of them
 * is not -- the others in the same list apply or fail on their own.
 */
internal object CampaignEffectApplier {
    /** Runs at the start of every effect's application. Tests make it change state and throw, to
     *  stand in for an effect that fails halfway; null in play. */
    internal var faultInjectionForTest: ((CampaignEffect, Player?) -> Unit)? = null

    /**
     * Applies [effects] to [player], skipping any already applied.
     *
     * [state] is both the idempotency ledger and the target for flag effects. Returns one outcome
     * per effect attempted on this call.
     */
    fun apply(
        effects: List<CampaignEffect>,
        player: Player?,
        state: CampaignNarrativeState,
    ): List<EffectOutcome> =
        effects.mapNotNull { effect ->
            if (state.effects.isApplied(effect.id)) return@mapNotNull null
            val outcome = applyOne(effect, player, state)
            if (outcome !is EffectOutcome.Failed) state.effects.markApplied(effect.id)
            outcome
        }

    @Suppress("TooGenericExceptionCaught")
    private fun applyOne(
        effect: CampaignEffect,
        player: Player?,
        state: CampaignNarrativeState,
    ): EffectOutcome {
        val before = player?.let(::CoreArmySnapshot)
        return try {
            faultInjectionForTest?.invoke(effect, player)
            execute(effect, player, state)
        } catch (e: Throwable) {
            before?.restore()
            console.warn("[OSADA] campaign effect '${effect.id}' failed to apply; it stays owed", e)
            EffectOutcome.Failed(effect, e)
        }
    }

    private fun execute(
        effect: CampaignEffect,
        player: Player?,
        state: CampaignNarrativeState,
    ): EffectOutcome =
        when (effect) {
            is CampaignEffect.SetFlag -> applied(effect) { state.setFlag(effect.flag) }
            is CampaignEffect.ClearFlag -> applied(effect) { state.clearFlag(effect.flag) }
            is CampaignEffect.Route -> applied(effect) { state.route.set(effect.scenarioIndex) }
            is CampaignEffect.Prestige -> onPlayer(effect, player) { it.awardPrestige(effect.amount) }
            is CampaignEffect.GrantUnit ->
                player?.let { applyGrantUnit(effect, it) } ?: EffectOutcome.Skipped(effect, NO_PLAYER)
            is CampaignEffect.GrantExperience -> onPlayer(effect, player) { applyExperience(effect, it) }
            is CampaignEffect.Resupply -> onPlayer(effect, player) { applyResupply(effect, it) }
            // Applied once the target battle has loaded, so its own record says which halves.
            is CampaignEffect.AutoRefit ->
                onPlayer(effect, player) {
                    CampaignAutoRefit.apply(it, GameHolder.instance?.campaign?.getCurrentScenario())
                }
            // Setup effects consumed by the scenario loader rather than the player object.
            is CampaignEffect.ShiftReinforcements,
            is CampaignEffect.UnlockEquipment,
            is CampaignEffect.DeploymentSlots,
            -> EffectOutcome.Applied(effect)
        }

    private inline fun applied(
        effect: CampaignEffect,
        change: () -> Unit,
    ): EffectOutcome {
        change()
        return EffectOutcome.Applied(effect)
    }

    /** An effect on the campaign player's army; consumed without change when there is no player. */
    private inline fun onPlayer(
        effect: CampaignEffect,
        player: Player?,
        change: (Player) -> Unit,
    ): EffectOutcome {
        val target = player ?: return EffectOutcome.Skipped(effect, NO_PLAYER)
        change(target)
        return EffectOutcome.Applied(effect)
    }

    private fun applyGrantUnit(
        effect: CampaignEffect.GrantUnit,
        player: Player,
    ): EffectOutcome {
        if (Equipment.getEquipment(effect.eqid) == null) {
            console.warn("[OSADA] grantUnit '${effect.id}' references eqid ${effect.eqid} absent from the efile")
            return EffectOutcome.Skipped(effect, "eqid ${effect.eqid} absent from the efile")
        }
        if (player.acquireUnit(effect.eqid, 0)) {
            player.getCoreUnitList().lastOrNull()?.let { unit ->
                unit.experience = effect.experience.coerceIn(0, UNIT_MAX_EXPERIENCE)
                unit.strength = effect.strength.coerceIn(1, EffectLimits.MAX_STRENGTH)
            }
        }
        return EffectOutcome.Applied(effect)
    }

    /** Experience is clamped to the engine cap; a bonus can top a unit up but never exceed it. */
    private fun applyExperience(
        effect: CampaignEffect.GrantExperience,
        player: Player,
    ) {
        player
            .getCoreUnitList()
            .filter { unit ->
                effect.unitClass == null || Equipment.getEquipment(unit.eqid)?.uclass == effect.unitClass
            }.forEach { unit ->
                unit.experience = (unit.experience + effect.amount).coerceIn(0, UNIT_MAX_EXPERIENCE)
            }
    }

    private fun applyResupply(
        effect: CampaignEffect.Resupply,
        player: Player,
    ) {
        player.getCoreUnitList().forEach { unit ->
            val data = unit.unitData(useReal = true)
            effect.strength?.let { unit.strength = unit.strength.coerceAtLeast(it) }
            if (effect.refuel) unit.fuel = data.fuel
            if (effect.rearm) unit.ammo = data.ammo
        }
    }

    private const val NO_PLAYER = "no campaign player"
}
