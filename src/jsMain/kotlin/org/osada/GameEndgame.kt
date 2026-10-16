package org.osada

import org.osada.campaign.CampaignNarrative
import org.osada.campaign.resolveEpilogue
import org.osada.hero.ArchiveRunStatus
import org.osada.hero.HeroArchiveService
import org.osada.hero.HeroCampaign
import org.osada.i18n.I18n
import org.osada.model.Equipment
import org.osada.model.Player
import org.osada.model.addOutcomeToDossier
import org.osada.model.cancelEquipmentLoad
import org.osada.model.collectPersistentCampaignUnits
import org.osada.model.deployReinforcement
import org.osada.model.effectivePrestigeIncome
import org.osada.model.ensureFormationIds
import org.osada.model.getPlayer
import org.osada.rules.CampaignPrestigeCap
import org.osada.rules.CampaignSwitches
import org.osada.save.SaveStatus
import org.osada.save.SaveStatusBus
import org.osada.scenario.CampaignTransition
import org.osada.scenario.ScenarioTextLocalization
import org.osada.scenario.TimedDefeatReason
import org.osada.scenario.getReinforcements
import org.osada.scenario.recordAfter
import org.osada.scenario.removeReinforcement
import org.osada.ui.HudLog
import org.osada.ui.MessageDialogs
import org.osada.ui.UIBuilder
import org.osada.ui.briefing.discardForTeardown
import org.osada.ui.handleReinforcementDeployment
import org.osada.ui.mainMenuButton
import org.osada.ui.message
import org.osada.ui.showAlert
import org.osada.ui.showCampaignEnd

/**
 * Ends the scenario in [winningSide]'s favour: all objectives captured on a move, an extended
 * condition met, or (with [reason] `NO_ENEMY_LEFT`) the other side eliminated in combat. Called from
 * the move and attack completions, which can finish after the player has opened the pause menu.
 *
 * A result that arrives under the menu is decided now -- `gameEnded` stops every later check and
 * order -- but presented only when the player returns to the battle (`PauseMenu.deferResult`): its
 * message used to open over the menu (game-logic audit GL-02, 2026-10-15).
 */
fun Game.handleMoveVictory(
    winningSide: Int,
    reason: EndGameType = EndGameType.MOVE_CAPTURE,
) {
    if (gameEnded) return
    // The tier the WINNER earned: an elimination can end the battle on the loser's turn.
    val outcome = scenario?.checkVictory(winningSide) ?: return
    when {
        pausedByMenu -> {
            gameEnded = true
            org.osada.ui.PauseMenu.deferResult {
                gameEnded = false
                handleMoveVictory(winningSide, reason)
            }
        }
        campaign != null -> continueCampaign(if (campaignPlayer?.side == winningSide) outcome else "lose", reason)
        else -> {
            gameEnded = true
            showStandaloneResult(winningSide, outcome, reason)
        }
    }
}

/**
 * The end of a standalone battle whose turns ran out.
 *
 * This used to be an unconditional DEFEAT banner, so a scenario with hold counts -- `forward2`
 * standalone, where the Soviet side wins by still holding 3/2/1 of its four cities -- told a player
 * who had won that they had lost. The result is `checkTimedOutcome`'s, and a defeat now says which
 * requirement was missed ([TimedDefeatReason]).
 */
internal fun Game.showStandaloneTimedOutcome() {
    val (outcome, side) = standaloneTimedOutcome ?: ("lose" to (scenario?.map?.currentPlayer?.side ?: 0))
    standaloneTimedOutcome = null
    val body =
        if (outcome == "lose") {
            scenario?.let { TimedDefeatReason.text(it, side) } ?: I18n.t("game.loss_reason.turns")
        } else {
            I18n.t("game.scenario.victory.body")
        }
    UIBuilder.message(localizedOutcomeName(outcome), body) { ui?.mainMenuButton("options") }
}

fun Game.continueCampaign(
    outcome: String,
    reason: EndGameType = EndGameType.MOVE_CAPTURE,
) {
    console.log("[OSADA] continueCampaign", outcome)
    val player = campaignPlayer ?: return
    // Where this result leads (`CampaignTransitions`), decided once and read by everything below:
    // the recorded route, the queued effects, the prestige cap and the transition itself.
    val transition = committableTransition(outcome, reason) ?: return
    // A player CHOICE (BGCchoice-style), committed earlier in this scenario's own briefing
    // dialogue, has replaced the winning outcome-branch gotos in [transition]; a loss keeps its own
    // transition (`CampaignRouting`). Consumed here either way, so it cannot leak into resolving
    // some later, unrelated transition.
    CampaignNarrative.takeCommittedRoute()
    // The scenario is definitively over at this single funnel, so this is the one correct place
    // to record the REAL outcome. recordScenarioCompletion is idempotent per visit: the
    // move-capture and end-turn completion paths can both reach here for the same battle.
    recordCampaignOutcome(outcome, transition)
    val capNote = awardOutcomePrestige(player, outcome, transition)
    // OpenSuite's *"Don't score"* (`rules/CampaignSwitches`): this battle leaves the campaign score
    // where it found it. The carried player IS the score at the start of the battle, since the
    // battle's own player starts at 0 and adds it (`Player.copy(accumulateScore = true)`). A battle
    // resumed from a save re-seeds that copy from the save, so it keeps what it had scored before
    // the save was made -- the lenient direction.
    if (CampaignSwitches.skipsScore(campaign!!.getCurrentScenario())) {
        savedCampaignPlayer?.let { player.score = it.score }
    }
    player.addOutcomeToDossier(outcome, scenario!!.name)
    OSGlue.reportScore(player.score)
    val carryOver = scenario!!.map.collectPersistentCampaignUnits(player)
    val outcomeLabel = localizedOutcomeName(outcome)
    player.getCoreUnitList().forEach { unit ->
        HeroCampaign.recordFormationEvent(
            unit = unit,
            eventId = "scenario_completed",
            turn = scenario!!.map.turn,
            location = I18n.t("game.history.outcome", mapOf("outcome" to outcomeLabel)),
        )
    }
    // Formation experience is captured HERE, before `setPlayerToHQ` drops destroyed units from the
    // core roster, so the archive keeps the number the dossier would have shown at the end of the
    // battle (`docs/heroes/hero-desk-and-archive.md` §4: archive before scenario cleanup
    // can discard a formation detail).
    val formationExperience =
        player
            .getCoreUnitList()
            .mapNotNull { unit -> unit.formationId?.takeIf { it.isNotEmpty() }?.let { it to unit.experience } }
            .toMap()
    archiveHeroRoster(formationExperience, ArchiveRunStatus.IN_PROGRESS)
    console.log(
        "[OSADA] campaign carry-over: ${carryOver.survivors}/${carryOver.candidates} of YOUR formations " +
            "carried forward; lost: destroyed=${carryOver.destroyed}, temporary=${carryOver.temporary}, " +
            "nodossier=${carryOver.noDossier} (re-minted ids=${carryOver.reMintedFormationIds}, not a loss)",
    )
    player.setPlayerToHQ()
    savedCampaignPlayer = Player().apply { copy(player) }
    auxiliaryScenarioUnitsFlag = true
    buildCoreUnitsFlag = false
    val outcomeText = campaign!!.getOutcomeText(outcome)
    val epilogue = campaign!!.resolveEpilogue(outcome)
    val text = if (epilogue == null) outcomeText else "$outcomeText<hr>$epilogue"
    nextScenarioData = campaign!!.advance(transition)
    continueCampaignFlag = true
    if (nextScenarioData == null) {
        val finalText = if (outcome == "lose") lossReason(reason) + text else text
        UIBuilder.showCampaignEnd(outcome, finalText) { ui?.mainMenuButton("options") }
        gameEnded = true
        gameStarted = false
        // The campaign register's "Completed" state, recorded here because this is the only place
        // that knows a campaign is over -- no further save is written once gameStarted is false,
        // so it can never be inferred from a stored generation. The outcome rides along so a
        // campaign that ended in DEFEAT is not labelled as one the player completed.
        state?.markCampaignRunCompleted(campaign!!.file, outcome)
        // The final upsert (§4). OSADA writes no autosave after a campaign ends, so without this
        // the archive would keep saying the run is still in progress and its survivors would never
        // present as retired from it. Idempotent: the same complete roster, one status later.
        archiveHeroRoster(formationExperience, ArchiveRunStatus.forOutcome(outcome))
        if (outcome != "lose") {
            OSGlue.reportAchievement(campaign!!.file)
        }
    } else {
        // A defeat the campaign survives still gets its reason: the author's text alone can
        // describe a different defeat from the one the player just had (`TimedDefeatReason`).
        val shown = (if (outcome == "lose") lossReason(reason) + text else text) + capNote
        UIBuilder.message(localizedOutcomeName(outcome), shown, narrative = true)
        if (outcome == "briliant") awardPrototype = true
    }
}

/**
 * The campaign's end-of-scenario award, cut to OG's prestige cap where the rule and the campaign
 * record call for it (`rules/CampaignPrestigeCap`). Returns a paragraph telling the player what the
 * cap withheld, or "" when it withheld nothing. The cap is measured BEFORE the award, against the
 * army still standing at the end of the battle.
 *
 * The award is the COMPLETED scenario's; the cap is the NEXT one's (OG Basic Tutorial p.3), the
 * record [transition] is about to continue with. This runs before that transition on purpose:
 * afterwards `getOutcomePrestige` would read the next scenario's award.
 */
private fun Game.awardOutcomePrestige(
    player: Player,
    outcome: String,
    transition: CampaignTransition,
): String {
    val full = player.effectivePrestigeIncome(campaign!!.getOutcomePrestige(outcome))
    val cap = CampaignPrestigeCap.capOf(campaign!!.recordAfter(transition))
    val granted = CampaignPrestigeCap.cappedAward(full, cap, player)
    player.prestige = (player.prestige + granted).coerceAtLeast(0)
    if (granted >= full) return ""
    return "<p>" +
        I18n.t(
            "game.campaign.prestige_cap",
            mapOf("cap" to (cap ?: 0), "granted" to granted, "full" to full),
        ) + "</p>"
}

/**
 * Upserts this campaign run's complete hero roster into the profile archive
 * (`docs/heroes/hero-desk-and-archive.md` §4).
 *
 * Runs inside `continueCampaign`, the single funnel that knows a mission outcome is committed, so
 * the archive is written in the same logical operation as the campaign transition. A failed write
 * never marks the mission incomplete — the game save has already committed by this point — but it
 * raises the persistent save-status warning, because a silently missing career is exactly the loss
 * the archive exists to prevent.
 */
private fun Game.archiveHeroRoster(
    formationExperience: Map<String, Int>,
    runStatus: ArchiveRunStatus,
) {
    val campaign = campaign ?: return
    val result =
        HeroArchiveService.upsert(
            roster = HeroCampaign.roster(),
            formationExperience = formationExperience,
            campaignRunId = campaign.file,
            campaignFile = campaign.file,
            campaignName = campaign.name,
            lastScenarioId = scenario?.name.orEmpty(),
            lastScenarioIndex = campaign.currentScenarioIndex,
            runStatus = runStatus,
        )
    if (result != null && !result.isSuccess) {
        SaveStatusBus.update(SaveStatus.Failed(result.message ?: result.kind.name))
    }
}

fun Game.getCampaignPlayer(): Player? = campaignPlayer

/**
 * Hands the spotting side to whoever is now playing, and prints the log's **turn banner**.
 *
 * This runs on every hand-off, which makes it the one place that can date everything after it. It
 * used to print only `humanSides`/`spotSide`/`side`, so a log had no turn numbers anywhere in it —
 * a bug report of the form "on turn 2 I saw X" could not be checked against its own log, and the
 * only way to tell which turn a line belonged to was to count these lines by hand. Player id, side
 * and type are all here too, because "the enemy's turn" is a claim about `type`, not about `side`.
 */
fun Game.setCurrentSide() {
    spotSide = if (humanSides == 2) scenario?.map?.currentPlayer?.side ?: 0 else humanSides
    val map = scenario?.map
    val player = map?.currentPlayer
    console.log(
        "[OSADA] === turn ${map?.turn}/${map?.maxTurns} · player ${player?.id} " +
            "(side ${player?.side}, ${player?.type?.name}) · spotSide=$spotSide ===",
    )
}

fun Game.deployReinforcements(
    turn: Int,
    playerId: Int,
) {
    var deployed = false
    val reinforcements = scenario?.getReinforcements(turn, playerId) ?: return
    val side = scenario!!.map.getPlayer(playerId).side
    reinforcements.forEach { reinf ->
        campaignPlayer
            ?.takeIf { it.id == playerId }
            ?.let { scenario!!.map.ensureFormationIds(it, listOf(reinf.unit)) }
        val pos = scenario!!.map.deployReinforcement(reinf.unit, reinf.row, reinf.col)
        if (pos != null) {
            deployed = true
            CombatLog.addReinforcement(reinf.unit)
            scenario!!.removeReinforcement(reinf.turn, reinf.id)
            val hex = scenario!!.map.map!![pos.row][pos.col]
            if (hex.isSpotted(spotSide)) {
                val isFriendly = spotSide == side
                ui?.showAlert(pos.row, pos.col, I18n.t("game.reinforcement.alert"), isFriendly)
            }
            // The floating "Reinforced!" alert is fog-gated, so a scripted reinforcement that
            // lands off-screen or in unspotted territory arrived with no notice at all. OG always
            // announces your OWN arrivals ("reinforcements have arrived"), so log those
            // unconditionally; the row is clickable and jumps to the unit.
            if (spotSide == side) {
                HudLog.addAt(
                    pos.row,
                    pos.col,
                    I18n.t(
                        "game.reinforcement.arrived",
                        mapOf("unit" to reinf.unit.unitData(true).name),
                    ),
                )
            }
        }
    }
    // Authored announcement for this wave (`<reinforce message="...">`), OG-style. Only for the
    // side the player is watching — the enemy's reinforcements are not theirs to be told about.
    if (deployed && spotSide == side) {
        scenario?.reinforcementMessages?.get(turn)?.let { authored ->
            UIBuilder.message(
                I18n.t("game.reinforcement.title"),
                ScenarioTextLocalization.reinforcementMessage(scenario?.file, turn, authored),
            )
        }
    }
    if (deployed) {
        // Reinforcements can introduce unit/transport eqids whose sprites were not part of the
        // initial cacheImages() pass. Re-cache (idempotent — already-loaded images are skipped)
        // and repaint so the newly deployed units are drawn instead of rendering invisible.
        ui?.render?.cacheImages { ui?.render?.render() }
        ui?.handleReinforcementDeployment()
    }
}

fun Game.cleanup() {
    console.log("[OSADA] cleanup")
    gameStarted = false
    waitUIAnimation = false
    ui?.render?.animator?.cancel()
    org.osada.ui.WeatherRenderer
        .stop()
    org.osada.ui.WeatherModel
        .stop()
    // User-owned music outlives the scenario; authored source finishes its current recording once.
    org.osada.ui.music.MusicLibraryPresenter
        .yieldToDecision()
    org.osada.ui.ScenarioMusic
        .play(null)
    org.osada.ui.music.MusicSession
        .context(null, null, null)
    // Nothing about the battle just finished may follow the player into the next one. Both of these
    // outlived the transition: HeroCampaign's queues are on a long-lived object cleared only by
    // reset() (a NEW RUN, not a new scenario), and MessageDialogs' boxes are plain DOM nodes under
    // #mainbody that no teardown touched. That is how a Frigate's hero announcement from N_Kiel
    // opened on Willhelmshafen turn 1.
    HeroCampaign.discardPendingAnnouncements()
    // A result held under the pause menu, and a briefing still loading its translations, belong to
    // the battle being torn down: neither may open over whatever is loaded next (audit GL-02/GL-04).
    org.osada.ui.PauseMenu
        .discardDeferredResult()
    org.osada.ui.briefing.ScenarioBriefingController
        .discardForTeardown()
    MessageDialogs.clearDynamicMessages()
    discardBattleQuestions()
    // An equipment load still in flight belongs to the battle being torn down (antipattern review
    // 2026-10-16, finding 1): its late response must not fill the tables, or complete, into the next.
    Equipment.cancelEquipmentLoad()
    state?.clear()
    scenario?.map?.cleanup()
    scenario = null
}

internal fun localizedOutcomeName(outcome: String): String =
    when (outcome) {
        "lose" -> I18n.t("game.outcome.lose")
        "victory" -> I18n.t("game.outcome.victory")
        "tactical" -> I18n.t("game.outcome.tactical")
        "briliant" -> I18n.t("game.outcome.brilliant")
        else -> outcome
    }

// Internal, not private: `offerRestartBeforeDefeat` (GameDefeatChoice.kt) states the same reason.
internal fun Game.lossReason(reason: EndGameType): String =
    when (reason) {
        EndGameType.MOVE_CAPTURE -> I18n.t("game.loss_reason.objectives")
        EndGameType.NO_TURNS_LEFT ->
            scenario
                ?.let { TimedDefeatReason.text(it, campaignPlayer?.side ?: 0) }
                ?: I18n.t("game.loss_reason.turns")
        EndGameType.NO_ENEMY_LEFT -> I18n.t("game.loss_reason.units")
    }
