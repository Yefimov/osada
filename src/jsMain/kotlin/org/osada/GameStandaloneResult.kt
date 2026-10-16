package org.osada

import org.osada.i18n.GameText
import org.osada.i18n.I18n
import org.osada.model.Equipment
import org.osada.model.getCountriesBySide
import org.osada.model.getCountryName
import org.osada.model.getPlayers
import org.osada.ui.UIBuilder
import org.osada.ui.mainMenuButton
import org.osada.ui.message

// Split from GameEndgame.kt (function-count limit): the standalone battle's result as the local
// player sees it.

/**
 * The side whose result a standalone battle announces as "yours": the one side local humans play.
 * Null for hot-seat (both sides local) and for an AI-only game, where nobody at this screen won or
 * lost and the result names the winner instead.
 */
internal fun Game.localStandaloneSide(): Int? =
    scenario
        ?.map
        ?.getPlayers()
        ?.filter { it.type == PlayerType.HUMAN_LOCAL }
        ?.map { it.side }
        ?.distinct()
        ?.singleOrNull()

/**
 * Announces a standalone battle won by [winningSide] at tier [outcome].
 *
 * The result follows the WINNER, not whoever's turn it is. It used to read the current player's
 * type, so a human attack that lost the human side's last unit announced a Brilliant Victory, and an
 * AI attack that lost the AI's last unit announced a Defeat (game-logic audit GL-01, 2026-10-15).
 */
internal fun Game.showStandaloneResult(
    winningSide: Int,
    outcome: String,
    reason: EndGameType,
) {
    val local = localStandaloneSide()
    val (title, body) =
        when {
            local == null ->
                localizedOutcomeName(outcome) to
                    I18n.t("game.scenario.side_won.body", mapOf("side" to sideDisplayName(winningSide)))
            local == winningSide -> localizedOutcomeName(outcome) to I18n.t("game.scenario.victory.body")
            reason == EndGameType.NO_ENEMY_LEFT -> I18n.t("game.outcome.lose") to I18n.t("game.loss_reason.units")
            else -> I18n.t("game.outcome.lose") to I18n.t("game.scenario.defeat.objectives.body")
        }
    UIBuilder.message(title, body) { ui?.mainMenuButton("options") }
}

/** The winning side's primary country ("Soviet Union"), or its generic name when it has none. */
private fun Game.sideDisplayName(side: Int): String =
    scenario
        ?.map
        ?.getCountriesBySide(side)
        ?.firstOrNull()
        ?.let { Equipment.getCountryName(it) }
        ?.takeIf { it.isNotBlank() && it != "Unknown" }
        ?: GameText.side(side)
