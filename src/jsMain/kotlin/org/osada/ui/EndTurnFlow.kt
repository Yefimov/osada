package org.osada.ui

import kotlinx.browser.window
import org.osada.CombatLog
import org.osada.PlayerType
import org.osada.UnitClass
import org.osada.i18n.I18n
import org.osada.model.getCountriesBySide
import org.osada.model.getUnits
import org.osada.model.reserveAtOpening
import org.osada.multiplayer.client.OsadaMultiplayer
import org.osada.multiplayer.command.EndPlayerTurn
import org.osada.showStandaloneTimedOutcome
import org.osada.uiSettings
import org.w3c.dom.events.MouseEvent

/**
 * The End Turn click -> (optional inline confirm) -> actual turn-end flow. Split from the former
 * `MenuController` god-class to stay within the project's function-count/class-size limits. Ready-
 * unit counts come from [readyUnitNavigator]; the badge itself lives there too.
 */
internal class EndTurnFlow(
    private val ui: UI,
    private val readyUnitNavigator: ReadyUnitNavigator,
) {
    private val endTurnConfirmTimeoutMs = 3000
    private var endTurnConfirmTimer: Int = 0

    /**
     * A phone held UPRIGHT ends the turn on the first tap, and is told the count before it rather
     * than after.
     *
     * The inline confirm rewrites the button into a whole sentence plus two glyphs
     * ([showEndTurnConfirm]). Desktop and landscape both have a bar wide enough to hold it. A
     * portrait phone does not: at 390px the top bar already spends its last ~30px of padding and
     * tracking on making the word *"Завершить"* fit (`mobile.css`, portrait `#osadaEndTurn`), so
     * *"10 units haven't acted. End turn?"* ran straight off the screen (reported 2026-09-07).
     *
     * The warning is moved, not dropped: [ReadyUnitNavigator.updateEndTurnButton] prints the count
     * in the button's own label there ("Завершить · 10"), where it stands for the whole turn
     * instead of for the three seconds after a tap. Every other layout — desktop, tablet and a
     * phone turned sideways — keeps the confirm and the `confirmEndTurn` preference untouched.
     */
    fun onEndTurnClick() {
        val map = ui.game.scenario?.map
        val humanTurn = map?.currentPlayer?.type == PlayerType.HUMAN_LOCAL
        val canOrder = ui.game.acceptsOrders && !ui.game.waitUIAnimation
        if (map == null || !humanTurn || !canOrder) return
        if (confirmLeavingReserve(map)) return
        val n = readyUnitNavigator.fullyReadyCount()
        if (n == 0 || !uiSettings.confirmEndTurn || MobileLayoutController.isPhonePortrait) {
            performEndTurn()
        } else {
            showEndTurnConfirm(n)
        }
    }

    /**
     * An opening deployment turn that would end with the army still in reserve asks first
     * (`GameMap.reserveAtOpening`), whatever the ready-units count or the `confirmEndTurn`
     * preference says. True while the card is up.
     */
    private fun confirmLeavingReserve(map: org.osada.model.GameMap): Boolean {
        val inReserve = map.currentPlayer?.let { map.reserveAtOpening(it) } ?: 0
        if (inReserve == 0) return false
        ConfirmCard.open(
            I18n.t("hud.end_turn.reserve_confirm.title"),
            I18n.plural("hud.end_turn.reserve_confirm.body", inReserve),
            I18n.t("hud.end_turn.reserve_confirm.confirm"),
        ) {
            cancelEndTurnConfirm()
            performEndTurn()
        }
        return true
    }

    /** Inline (no-modal) confirm: the button morphs into "N can still act. End turn? ✓ ✗" for ~3s. */
    private fun showEndTurnConfirm(n: Int) {
        val btn = byId("osadaEndTurn") ?: return
        btn.setAttribute("confirming", "on")
        btn.className = "osada-et osada-et--confirm"
        btn.title = ""
        clearTag(btn)
        val msg = addTag(btn, "span")
        msg.className = "osada-et__msg"
        msg.textContent = I18n.plural("hud.end_turn.confirm", n)
        val yes = addTag(btn, "span")
        yes.className = "osada-et__yes"
        yes.innerHTML = "✓"
        yes.title = I18n.t("hud.end_turn.confirm_yes.help")
        val no = addTag(btn, "span")
        no.className = "osada-et__no"
        no.innerHTML = "✗"
        no.title = I18n.t("common.cancel.label")
        yes.onclick = { e: MouseEvent ->
            e.stopPropagation()
            cancelEndTurnConfirm()
            performEndTurn()
        }
        no.onclick = { e: MouseEvent ->
            e.stopPropagation()
            cancelEndTurnConfirm()
            readyUnitNavigator.updateTurnControls()
        }
        btn.onclick = { e: MouseEvent -> e.stopPropagation() }
        endTurnConfirmTimer =
            window.setTimeout({
                cancelEndTurnConfirm()
                readyUnitNavigator.updateTurnControls()
            }, endTurnConfirmTimeoutMs)
    }

    private fun cancelEndTurnConfirm() {
        if (endTurnConfirmTimer != 0) {
            window.clearTimeout(endTurnConfirmTimer)
            endTurnConfirmTimer = 0
        }
        byId("osadaEndTurn")?.removeAttribute("confirming")
    }

    /** The actual turn-end: closes transient windows and hands off to the game engine, then
     *  refreshes for the next player. Extracted from the old double-tap handler. */
    private fun performEndTurn() {
        val map = ui.game.scenario?.map ?: return
        cancelEndTurnConfirm()
        if (isVisible("equipment")) {
            hideEquipmentWindow()
            makeHidden("container-unitlist")
            ui.hideUnitInfoIfNotPinned()
        }
        // Outside the `isVisible` branch on purpose: the equipment window's own ✕ hides the window
        // but deliberately leaves deployMode set, so a turn ended after closing it that way carried
        // the flag into the next player's turn and drew THEIR deploy zone (see MapRenderer).
        setDeployMode(false, "turn ended")
        DeploymentSelection.reset()
        byId("buy")?.let { toggleButton(it, false) }
        if (isVisible("unit-info")) makeHidden("unit-info")
        // Same reason as the fold: a hidden card must not leave its band behind in the zone.
        BottomZoneBuilder.onPlayerCardHidden()
        UICombatLog.forceClose()
        makeHidden("uiToolTip")
        val current = map.currentPlayer
        // In a room the turn ends on the host, which publishes the next player's state; ending it
        // on this copy alone let the two participants' games run apart.
        val turnEnded = current?.type == PlayerType.HUMAN_LOCAL && endTurnHere(current)
        if (turnEnded) {
            if (ui.game.gameEnded && ui.game.gameStarted) {
                ui.game.showStandaloneTimedOutcome()
            } else {
                ui.countriesOnSpotSide = map.getCountriesBySide(ui.game.spotSide)
                UIBuilder.setDefaultUserSelections()
                CombatLog.reset()
                ui.updateEquipmentWindow(UnitClass.TANK.value)
                uiUnitSelectNext()
                ui.updateStatusBar()
                // map.currentPlayer is already the NEXT player at this point (GameMap.endTurn
                // advances it); log whose turn is starting.
                map.currentPlayer?.let { next ->
                    HudLog.add(
                        I18n.t(
                            "hud.turn_started",
                            mapOf(
                                "turn" to map.turn,
                                "maxTurns" to map.maxTurns,
                                "country" to next.getCountryName(),
                            ),
                        ),
                    )
                }
            }
        }
    }

    /**
     * Ends [current]'s turn and says whether it ended ON THIS CLIENT. In a room the turn ends on the
     * host, which publishes the next player's state -- ending it on this copy alone let the two
     * participants' games run apart. On a peer the host's snapshot then rebuilds the whole screen,
     * so nothing is refreshed here; on the host the turn has already changed.
     */
    private fun endTurnHere(current: org.osada.model.Player): Boolean =
        if (OsadaMultiplayer.active) {
            OsadaMultiplayer.submitOrder(EndPlayerTurn(current.id))
            ui.game.scenario
                ?.map
                ?.currentPlayer !== current
        } else {
            ui.game.endTurn()
            true
        }

    private fun uiUnitSelectNext() {
        val map = ui.game.scenario?.map
        val player = map?.currentPlayer
        if (map == null || player == null) return
        val unit = map.getUnits().firstOrNull { isSelectableGroundOrNavalUnit(it, player.id) } ?: return
        ui.uiUnitSelect(unit)
        unit.getPos()?.let { ui.uiSetCellOnViewPort(it) }
    }

    private fun isSelectableGroundOrNavalUnit(
        unit: org.osada.model.GameUnit,
        playerId: Int,
    ): Boolean {
        val uclass = if (unit.player?.id == playerId) unit.unitData(true).uclass else null
        return uclass != null &&
            uclass != UnitClass.FIGHTER.value &&
            uclass != UnitClass.LEVEL_BOMBER.value &&
            uclass != UnitClass.TACTICAL_BOMBER.value
    }
}
