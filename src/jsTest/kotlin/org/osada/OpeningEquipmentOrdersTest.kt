package org.osada

import kotlinx.browser.document
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.Player
import org.osada.model.addPlayer
import org.osada.model.allocMap
import org.osada.model.buyUnit
import org.osada.scenario.Scenario
import org.osada.ui.EquipmentWindowController
import org.osada.ui.UI
import org.osada.ui.byId
import org.osada.ui.equipmentWindowButtons
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The opening gap (`Game.acceptsOrders`) closes the equipment window's orders as well as End Turn
 * and the map (review, 2026-10-15): after BEGIN, before the map had loaded, B -> Purchase -> Buy
 * spent prestige and grew the reserve, and the purchase then went into the Restart Mission
 * checkpoint. Driven through the window's own `equipmentWindowButtons("buy")` handler.
 *
 * The `UI` is a bare instance (its prototype, with `game` and the real equipment-window controller
 * set) rather than a constructed one:
 * building a whole HUD here left global listeners and state that broke later DOM tests, and the
 * refusal under test happens before the handler touches any part of the HUD.
 */
class OpeningEquipmentOrdersTest {
    private var previousGame: Game? = null
    private var createdSelection: HTMLElement? = null

    @BeforeTest
    fun setup() {
        previousGame = GameHolder.instance
        js("if (typeof window.scenariolist === 'undefined') { window.scenariolist = [['Test Theater']]; }")
        // The equipment window's selection holder comes from index.html.
        if (byId("eqUserSel") == null) {
            createdSelection =
                (document.createElement("div") as HTMLElement).also {
                    it.id = "eqUserSel"
                    document.body?.appendChild(it)
                }
        }
        Equipment.putEquipment(
            EQID,
            EquipmentData().apply {
                name = "Test Rifles"
                cost = 10
                uclass = UnitClass.INFANTRY.value
            },
        )
    }

    @AfterTest
    fun cleanup() {
        createdSelection?.remove()
        createdSelection = null
        GameHolder.instance = previousGame
    }

    private fun bareUi(game: Game): UI {
        val ui: dynamic = js("Object.create")(UI::class.js.asDynamic().prototype)
        ui.game_1 = game
        // The real window controller and its buttons: the path the Buy button takes.
        ui.eqWindowController_1 = EquipmentWindowController(ui.unsafeCast<UI>())
        return ui.unsafeCast<UI>()
    }

    private fun player(prestige: Int) =
        Player().apply {
            id = 0
            side = 0
            this.prestige = prestige
        }

    private fun gameFor(player: Player): Game {
        val map =
            GameMap().apply {
                rows = 4
                cols = 4
                allocMap()
                addPlayer(player)
                addPlayer(Player().apply { id = 1 })
                currentPlayer = player
            }
        return Game()
            .apply {
                scenario = Scenario(null).apply { this.map = map }
                gameStarted = true
            }.also { GameHolder.instance = it }
    }

    @Test
    fun aPurchaseBeforeTheOpeningReleasesTheBattleChangesNothing() {
        val buyer = player(1000)
        val game = gameFor(buyer)
        game.openingPending = true
        val selection = byId("eqUserSel")!!.asDynamic()
        selection.equnit = EQID
        selection.eqtransport = -1

        bareUi(game).equipmentWindowButtons("buy")

        assertEquals(1000, buyer.prestige, "BEGIN pressed, map still loading: no prestige spent")
        assertEquals(0, buyer.getCoreUnitList().size, "and nothing added to the reserve")
        game.gameStarted = false
    }

    @Test
    fun theSamePurchaseIsOtherwiseAvailable() {
        // Guards the test above against passing for the wrong reason: this unit can be bought.
        val buyer = player(1000)
        gameFor(buyer).gameStarted = false
        assertTrue(buyer.buyUnit(EQID, -1))
        assertEquals(1, buyer.getCoreUnitList().size)
        assertTrue(buyer.prestige < 1000)
    }

    private companion object {
        const val EQID = 9_421
    }
}
