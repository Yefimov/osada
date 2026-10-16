package org.osada

import org.osada.i18n.I18n
import org.osada.model.Equipment
import org.osada.model.Player
import org.osada.model.addPlayersEquipment
import org.osada.model.cancelEquipmentLoad
import org.osada.ui.BootCurtain
import org.osada.ui.ConfirmCard
import org.osada.ui.ScenarioLoadingCurtain
import org.osada.ui.StartMenuBuilder
import org.osada.ui.makeVisible

/**
 * Loads a battle's equipment and, when a file cannot be read, asks the player what to do instead of
 * leaving the loading screen up for ever (antipattern review 2026-10-16, finding 1).
 *
 * Retry repeats the same request and, once it succeeds, continues into the same [onComplete] -- the
 * scenario or save being loaded is still in hand, so nothing before the equipment step reruns.
 * Back to menu abandons the load. A teardown while the question is open (`Game.cleanup`) closes it
 * without an answer, and cancels the load it belongs to.
 */
internal object EquipmentLoadRecovery {
    fun load(
        players: List<Player>,
        requiredEqids: Set<Int>,
        onComplete: () -> Unit,
    ) {
        Equipment.addPlayersEquipment(
            players,
            requiredEqids,
            onFailure = { failure ->
                console.error("[osada] equipment load failed: files ${failure.files} (${failure.reason})")
                ask(retry = { load(players, requiredEqids, onComplete) })
            },
            onComplete = onComplete,
        )
    }

    private fun ask(retry: () -> Unit) {
        ConfirmCard.openChoice(
            I18n.t("game.error.equipment.title"),
            I18n.t("game.error.equipment.body"),
            I18n.t("game.error.equipment.retry"),
            I18n.t("game.error.equipment.back"),
            onCancel = ::backToMenu,
            onConfirm = retry,
        )
    }

    /**
     * The start menu, with nothing half-loaded left behind it. The page-load restore reaches here
     * before any UI exists, so this builds it exactly as that restore's own failure path does.
     */
    private fun backToMenu() {
        Equipment.cancelEquipmentLoad()
        ScenarioLoadingCurtain.hide()
        BootCurtain.hide()
        val game = GameHolder.instance ?: return
        game.gameEnded = true
        if (game.ui == null) game.ui = org.osada.ui.UI(game)
        makeVisible("startmenu")
        makeVisible("smMain")
        StartMenuBuilder.applyContinueButtonState()
    }
}
