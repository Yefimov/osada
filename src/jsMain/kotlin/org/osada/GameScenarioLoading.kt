package org.osada

import org.osada.campaign.CampaignNarrative
import org.osada.campaign.OwedRetryMoment
import org.osada.hero.HeroCampaign
import org.osada.hero.LeaderMigration
import org.osada.model.acquireUnit
import org.osada.model.buildCoreUnitList
import org.osada.model.enrollAuthoredCoreUnits
import org.osada.model.ensureFormationIds
import org.osada.model.getPlayers
import org.osada.model.getUnits
import org.osada.model.initDossier
import org.osada.model.keepScenarioUnitsAsAuxiliary
import org.osada.model.restoreCoreUnitList
import org.osada.rules.CampaignStartPrestige
import org.osada.scenario.getAwardPrototype
import org.osada.scenario.getBalancedPrestige
import org.osada.ui.UI
import org.osada.ui.UIBuilder
import org.osada.ui.briefing.CampaignBriefingCatalog
import org.osada.ui.hideStartMenu
import org.osada.ui.showPrototypeAwardMessage

/**
 * Applies a restored save's core roster, which `GameStateRestore.restoreCampaign` parks rather than
 * applying itself: [Game.campaignPlayer] is assigned by `setupPlayers()`, which runs after the
 * campaign block has been read, so restoring there always saw a null player and silently dropped
 * the whole roster.
 *
 * Consumed exactly once, and before `ensureFormationIds`, so restored core units keep the formation
 * ids they were saved with instead of being minted new ones.
 *
 * `internal`, not `private`: [Game.setupGameState] -- the completion of every `restoreFromString`
 * call (a saved-game load, "Continue" on a campaign run, and `MissionRestartCheckpoint.restart`) --
 * calls this too. Those paths never run `onScenarioLoadFinished`/`handleCampaignScenarioLoaded` at
 * all, so a save's undeployed reserve was parked in [Game.pendingCoreUnitRestore] and never claimed:
 * the roster came back with every on-map unit but an empty reserve tray (2026-08-19 user report --
 * "if I Restart the campaign my Reserves are empty"). Safe to call from both places: consuming sets
 * the field to `null`, so whichever call site runs second is a no-op.
 */
internal fun Game.applyPendingCoreUnitRestore() {
    val pending = pendingCoreUnitRestore ?: return
    pendingCoreUnitRestore = null
    val player = campaignPlayer ?: return
    scenario!!.map.restoreCoreUnitList(player, pending.savedUnits)
    // Idempotent, so running it on an already-migrated save changes nothing.
    LeaderMigration.migrate(player, pending.campaignFile)
}

internal fun Game.handleCampaignScenarioLoaded(fromRestore: Boolean = false) {
    console.log("[OSADA] onScenarioLoadFinished campaign branch")
    if (buildCoreUnitsFlag) {
        campaignPlayer?.prestige = campaign!!.startprestige
        campaignPlayer?.initDossier()
        scenario!!.map.buildCoreUnitList(campaignPlayer!!)
        // No lift into the tray any more, `deployPhase` or not: OG's undeployed pool arrives in the
        // tray by itself (`<reserve>`, [enlistAuthoredReserve]), and a formation the author PLACED
        // on a deploy hex -- Falciu 1's Mineclearer -- stays where OG has it.
    }
    rebuildRestartedCore()
    applyPendingCoreUnitRestore()
    // The battle's own force stays as auxiliaries (`keepScenarioUnitsAsAuxiliary`). Before the
    // formation ids below, so a unit that is only lent for this battle is never minted one.
    if (auxiliaryScenarioUnitsFlag) scenario!!.map.keepScenarioUnitsAsAuxiliary(campaignPlayer!!)
    // The player's whole force is their army and thus hero-eligible (§9.1) — not just the units on
    // deployment hexes. Mint a formation id for every remaining on-map unit so a pre-placed campaign
    // enters the hero system instead of falling back to the dossier-less legacy leader.
    campaignPlayer?.let { player ->
        val scriptedReinforcements =
            scenario!!
                .reinforcements.values
                .flatten()
                .map { it.unit }
        scenario!!.map.ensureFormationIds(player, scriptedReinforcements)
        // OG's Make Core, for EVERY scenario rather than only the first.
        //
        // `buildCoreUnitList` covers scenario 1 and `GameMap.addUnit` covers a formation that
        // arrives mid-battle, but scenario 2+ reaches this handler with neither: its roster is
        // carried over by `Player.copy` and nothing sweeps the newly loaded map. Without this line a
        // Make Core unit authored into a later scenario would wear the marker, be skipped by
        // `keepScenarioUnitsAsAuxiliary` because it wears it, and still vanish at the NEXT transition
        // because `setPlayerToHQ` only walks the roster.
        //
        // Idempotent, so running it on scenario 1 straight after `buildCoreUnitList` costs nothing.
        // Placed after `ensureFormationIds` so every unit already carries the id it will keep.
        scenario!!.map.enrollAuthoredCoreUnits(player)
    }
    refreshHeroCampaignContext()
    // Consume next-scenario effects queued by the previous transition, after the core roster
    // exists and before the player receives control -- a fresh load only (`consumePendingFor`).
    // Effects still owed from an earlier failure go first, so one that fails now waits for the next
    // load instead of being retried in the same breath; one owed for an earlier battle's opening is
    // dropped here (`CampaignEffectRecovery`). A restore did its retry in `Game.setupGameState`, the
    // completion every restore runs before this one.
    if (!fromRestore) {
        retryOwedCampaignEffects(OwedRetryMoment.BATTLE_LOAD)
        applyPendingCampaignEffects()
    }
    if (!fromRestore) {
        creditCampaignStartPrestige()
        // A fresh battle is a new visit of its scenario; a restored one keeps the visit its save
        // pinned, so finishing it again is still a duplicate (`campaign/ScenarioVisits`).
        (campaign?.getCurrentScenario()?.scenario as? String)?.let { CampaignNarrative.beginVisit(it) }
    }
    // OG's `no prototypes`: a scenario may refuse the award outright. Null (source unreadable)
    // means permitted, the same direction every other authored switch reads (§AD).
    if (awardPrototype && scenario?.prototypesAllowed != false) {
        val prototype = scenario!!.getAwardPrototype(campaignPlayer!!.country + 1)
        if (prototype > 0) {
            campaignPlayer?.acquireUnit(prototype, 0)
            awardPrototype = false
            UIBuilder.showPrototypeAwardMessage(prototype)
        }
    }
    state?.saveCampaign()
}

/** OpenSuite's *"Restart (lose) Core units"* (`Game.applyCoreSwitches`): this battle's own placed
 *  units become the roster, as on a campaign's first battle, but the carried prestige is kept. */
private fun Game.rebuildRestartedCore() {
    if (!restartCoreFlag) return
    restartCoreFlag = false
    campaignPlayer?.let { scenario!!.map.buildCoreUnitList(it) }
}

/**
 * OG's per-scenario starting budgets (`rules/CampaignStartPrestige`). A fresh battle only: a restored
 * one carries every player's prestige in its save, and crediting it again would pay it twice.
 */
private fun Game.creditCampaignStartPrestige() {
    val human = campaignPlayer ?: return
    CampaignStartPrestige.apply(campaign?.getCurrentScenario(), human, scenario!!.map.getPlayers().toList())
}

internal fun Game.handleStandaloneScenarioLoaded(fromRestore: Boolean) {
    console.log("[OSADA] onScenarioLoadFinished scenario branch")
    scenario!!.showStatistics()
    if (!fromRestore && scenario!!.file != "tutorial.xml") {
        scenario!!.map.getPlayers().forEach { player ->
            player.prestige = scenario!!.getBalancedPrestige(player.side)
        }
    }
}

internal fun Game.ensureUiCreated() {
    if (ui != null) return
    ui = UI(this)
    val uiInstance = ui
    console.log("Game: created UI instance", uiInstance)
    js("window.game.ui = uiInstance")
    js("window.ui = uiInstance")
    console.log("[OSADA] onScenarioLoadFinished hiding start menu")
    UIBuilder.hideStartMenu()
}

internal fun Game.onCampaignLoadFinished() {
    console.log("[OSADA] onCampaignLoadFinished")
    savedCampaignPlayer = null
    auxiliaryScenarioUnitsFlag = false
    buildCoreUnitsFlag = true
    val current = campaign?.getCurrentScenario()
    if (current != null) {
        val scenarioFile = current.scenario as String
        val intro = current.intro as? String
        pendingScenarioBriefing = resolveScenarioBriefing(current, scenarioFile)
        newScenario(scenarioFile, intro)
    }
}

private fun Game.extractScenarioBriefing(data: dynamic): dynamic {
    if (data == null || data == undefined) return null
    return firstPresent(data.briefing, data.dialogue, data.dialogues)
}

private fun Game.firstPresent(vararg candidates: dynamic): dynamic {
    for (candidate in candidates) {
        if (candidate != null && candidate != undefined) return candidate
    }
    return null
}

internal fun Game.resolveScenarioBriefing(
    data: dynamic,
    scenarioFile: String,
): dynamic {
    val embedded = extractScenarioBriefing(data)
    val resolved =
        if (embedded != null && embedded != undefined) {
            embedded
        } else {
            CampaignBriefingCatalog.forScenario(scenarioFile)
        }
    console.log(
        "[OSADA] campaign briefing resolved",
        scenarioFile,
        resolved != null && resolved != undefined,
    )
    return resolved
}

/**
 * Tells the hero system which campaign/scenario/year it is now in, so an emergence check deep in
 * combat can seed deterministically and date a new officer's biography. Runs after the scenario
 * date is set, on a fresh campaign battle ([handleCampaignScenarioLoaded]) and on a restored one
 * (`Game.setupGameState`).
 */
internal fun Game.refreshHeroCampaignContext() {
    HeroCampaign.setContext(
        campaignId = campaign!!.file,
        scenarioIndex = campaign!!.currentScenarioIndex,
        serviceYear = scenario!!.date.getFullYear(),
        country = campaignPlayer?.country,
        availableUnitClasses =
            buildSet {
                campaignPlayer
                    ?.getCoreUnitList()
                    ?.filterNot { it.isTemporaryBorrowed }
                    ?.mapTo(this) { it.unitData().uclass }
                scenario!!
                    .map
                    .getUnits()
                    .filter { it.owner == campaignPlayer?.id && !it.isTemporaryBorrowed }
                    .mapTo(this) { it.unitData().uclass }
                scenario!!
                    .reinforcements.values
                    .flatten()
                    .map { it.unit }
                    .filter { it.owner == campaignPlayer?.id && !it.isTemporaryBorrowed }
                    .mapTo(this) { it.unitData().uclass }
            },
    )
}
