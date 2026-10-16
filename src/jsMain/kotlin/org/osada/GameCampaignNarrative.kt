package org.osada

import org.osada.campaign.CampaignEffectParser
import org.osada.campaign.CampaignEffectRecovery
import org.osada.campaign.CampaignNarrative
import org.osada.campaign.OwedRetryMoment
import org.osada.campaign.ScenarioActionParser
import org.osada.campaign.ScenarioEndState
import org.osada.rules.CampaignAutoRefit
import org.osada.scenario.CampaignTransition
import org.osada.scenario.fileAfter
import org.osada.scenario.firedEventIds
import org.osada.scenario.getCurrentScenarioActions
import org.osada.scenario.getOutcomeEffects
import org.osada.scenario.recordAfter

/*
 * Bridges the running game to the campaign narrative system. Everything here is a no-op outside a
 * campaign, so standalone scenarios are untouched.
 */

/**
 * Records the REAL outcome of the scenario that just finished, together with the route the
 * existing campaign routing selected and any optional objectives that live end-state satisfied.
 *
 * Called from `Game.continueCampaign`, the single point at which the engine has definitively
 * completed a scenario. Must run BEFORE `Campaign.advance` moves the index, so the "current"
 * scenario is still the one that was played.
 *
 * [transition] is the one `continueCampaign` is about to take (a committed `CampaignEffect.Route`
 * already folded in), so the recorded route and the queued outcome effects agree with where the
 * campaign is actually headed.
 */
internal fun Game.recordCampaignOutcome(
    outcome: String,
    transition: CampaignTransition,
) {
    val activeCampaign = campaign ?: return
    val scenarioFile = activeCampaign.getCurrentScenario()?.scenario as? String ?: return
    val nextScenario = activeCampaign.fileAfter(transition)
    val recorded =
        CampaignNarrative.recordScenarioCompletion(
            scenarioFile = scenarioFile,
            outcome = outcome,
            nextScenario = nextScenario,
            actionRules = ScenarioActionParser.parseList(activeCampaign.getCurrentScenarioActions()),
            endState = buildScenarioEndState(),
        )
    // Queue this grade's authored consequences for the battle the campaign routes to. Guarded by
    // `recorded` so a duplicate completion cannot queue them twice, and skipped entirely when the
    // campaign ends here (no next scenario to carry them into).
    if (recorded && nextScenario != null) {
        CampaignNarrative.queueForNextScenario(
            targetScenario = nextScenario,
            effects = CampaignEffectParser.parseList(activeCampaign.getOutcomeEffects(outcome)),
        )
    }
    // OG's between-battle refit rides the same queue, so it inherits exactly-once application and
    // survives a save made inside the next battle (`rules/CampaignAutoRefit`). Deliberately OUTSIDE
    // the `recorded` guard, which before visits (2026-10-14) was per scenario FILE for the whole run:
    // a mission replayed after a defeat that loops back to it (`rcampdfr`'s `rcampper`) reached its
    // next battle with no refit. `CampaignAutoRefit.nextEffect` stops a duplicate completion itself.
    if (nextScenario != null &&
        CampaignAutoRefit.enabled() &&
        CampaignAutoRefit.authoredFor(activeCampaign.recordAfter(transition))
    ) {
        CampaignAutoRefit.nextEffect(CampaignNarrative.state.effects, scenarioFile, nextScenario)?.let {
            CampaignNarrative.queueForNextScenario(targetScenario = nextScenario, effects = listOf(it))
        }
    }
}

/**
 * Snapshot of live facts for optional-objective evaluation. Null when the map or campaign player is
 * unavailable, in which case the outcome is still recorded but no optional objective is credited —
 * never the reverse.
 *
 * Also used MID-BATTLE by the objectives rail's preview
 * (`docs/design/action-affordances-and-objectives.md` §9). That is safe precisely because this is a
 * read of live state and `ScenarioActionEvaluator.evaluate` is pure: previewing records no campaign
 * fact, queues no effect and touches no ledger. What the preview reports is therefore "satisfied as
 * of right now", which is why the rail must label it that way rather than as `Complete`.
 */
internal fun Game.buildScenarioEndState(): ScenarioEndState? {
    val map = scenario?.map
    val player = campaignPlayer
    return if (map == null || player == null) {
        null
    } else {
        ScenarioEndState(
            map = map,
            playerSide = player.side,
            turn = map.turn,
            coreLosses = player.getCoreUnitList().count { it.destroyed },
            firedEvents = scenario?.firedEventIds() ?: emptySet(),
        )
    }
}

/**
 * Retries the campaign effects that failed earlier in this run (`CampaignEffectRecovery.retryOwed`), on
 * every campaign battle load and every restore; [moment] decides which of them may land here. Never
 * in a room, host included: a peer's restore is the host's snapshot and must not apply anything, and
 * this call cannot tell the two apart, so whatever a room owes waits for the next solo load.
 */
internal fun Game.retryOwedCampaignEffects(moment: OwedRetryMoment) {
    val scenarioFile = scenario?.file ?: return
    if (campaign == null || org.osada.multiplayer.client.OsadaMultiplayer.active) return
    CampaignEffectRecovery.retryOwed(scenarioFile, campaignPlayer, moment)
}

/**
 * Consumes the effects queued for the scenario that has just loaded, once, before the player
 * receives control. A fresh load only: restoring a save already inside the scenario applies
 * nothing, because consumption both dequeues the effect and marks its id applied, and the save
 * carries both facts (`CampaignNarrative.consumePendingFor`).
 */
internal fun Game.applyPendingCampaignEffects() {
    val scenarioFile = scenario?.file ?: return
    if (campaign == null) return
    CampaignNarrative.consumePendingFor(scenarioFile, campaignPlayer)
}
