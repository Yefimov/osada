package org.osada.campaign

import org.osada.model.Player

/** When owed effects are retried (`CampaignEffectRecovery.retryOwed`). */
internal enum class OwedRetryMoment {
    /** A fresh campaign battle load: a new visit, so every earlier battle's opening has passed. */
    BATTLE_LOAD,

    /** A restore at the start of its battle: written before the opening handed over control
     *  (`Game.openingPending`), or the Restart Mission checkpoint. */
    OPENING_RESTORE,

    /** A restore of a battle already under way. */
    BATTLE_RESTORE,
}

/**
 * What happens to a campaign effect that FAILED (antipattern review 2026-10-16, finding 2): it is
 * owed, not lost, and the player is told.
 *
 * Recording a dialogue choice and dequeuing a transition's pending effect both happen BEFORE the
 * effect is applied, so neither path would ever reach a failed effect again on its own. It is
 * recorded in the ledger's owed list instead -- part of the save, and kept apart from the
 * transition queue (`CampaignEffectLedger.owed`) -- with the scenario it was owed in, and
 * [retryOwed] attempts it again. Rolled back on failure (`CoreArmySnapshot`), a retry cannot apply
 * half of it twice.
 *
 * **Where a retry may land depends on the effect** (review of the owed-effect fix, 2026-10-16). A
 * prestige award, a granted unit, an experience award or a flag is the player's for the whole run, so
 * it is retried at the next load or restore wherever that is -- experience lands on the roster of
 * the battle it reaches (owner decision 2026-10-16: an experience reward is never lost between
 * missions). Everything else is about the OPENING of the battle it was owed in: the refit on
 * arrival, a briefing's resupply, a route choice that picks that battle's successor, a setup
 * switch. Retried mid-battle, a refit would be a free
 * one at turn 6; retried on entering a later battle, it would run under THAT battle's record --
 * refitting where the author switched it off, or before a briefing whose own resupply choice it
 * would make worthless (`CampaignAutoRefit.authoredFor`). Such an effect is retried only by a
 * restore at the start of its own battle, kept owed through a restore later in it (Restart Mission
 * can still deliver it), and dropped, with a warning, once the next battle loads.
 */
internal object CampaignEffectRecovery {
    fun keepFailuresOwed(
        state: CampaignNarrativeState,
        scenarioFile: String,
        outcomes: List<EffectOutcome>,
    ) {
        val failed = outcomes.filterIsInstance<EffectOutcome.Failed>()
        if (failed.isEmpty()) return
        failed.forEach { state.effects.owe(PendingEffect(scenarioFile, it.effect)) }
        CampaignEffectFailureNotice.show(boundToOpening = failed.any { bindsToOpening(it.effect) })
    }

    /**
     * Attempts again, on [player] in the battle [scenarioFile] that has just loaded or been restored,
     * every owed effect that [moment] may deliver (see the class comment). An effect that fails
     * again stays owed under its ORIGINAL scenario, without a second notice. Returns the ids applied
     * now.
     */
    fun retryOwed(
        scenarioFile: String,
        player: Player?,
        moment: OwedRetryMoment,
    ): List<String> {
        val state = CampaignNarrative.state
        val owed = state.effects.takeOwed()
        if (owed.isEmpty()) return emptyList()
        val (due, held) = owed.partition { isDue(it, scenarioFile, moment) }
        if (moment == OwedRetryMoment.BATTLE_LOAD) {
            if (held.isNotEmpty()) {
                console.warn(
                    "[OSADA] dropping owed campaign effect(s) whose battle has passed: " +
                        held.joinToString { "'${it.effect.id}' (${it.targetScenario})" },
                )
            }
        } else {
            held.forEach(state.effects::owe)
        }
        val origins = due.associateBy { it.effect.id }
        val outcomes = CampaignEffectApplier.apply(due.map { it.effect }, player, state)
        outcomes
            .filterIsInstance<EffectOutcome.Failed>()
            .forEach { failed -> origins[failed.effect.id]?.let(state.effects::owe) }
        return outcomes.appliedIds()
    }

    private fun isDue(
        owed: PendingEffect,
        scenarioFile: String,
        moment: OwedRetryMoment,
    ): Boolean =
        !bindsToOpening(owed.effect) ||
            (moment == OwedRetryMoment.OPENING_RESTORE && owed.targetScenario == scenarioFile)

    /** Whether [effect] means something only at the opening of the battle it was owed in.
     *  Exhaustive on purpose: a new effect type must be placed on one side or the other. */
    fun bindsToOpening(effect: CampaignEffect): Boolean =
        when (effect) {
            is CampaignEffect.Prestige,
            is CampaignEffect.GrantUnit,
            is CampaignEffect.GrantExperience,
            is CampaignEffect.SetFlag,
            is CampaignEffect.ClearFlag,
            -> false
            is CampaignEffect.AutoRefit,
            is CampaignEffect.Resupply,
            is CampaignEffect.Route,
            is CampaignEffect.ShiftReinforcements,
            is CampaignEffect.UnlockEquipment,
            is CampaignEffect.DeploymentSlots,
            -> true
        }
}
