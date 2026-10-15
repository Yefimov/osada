package org.osada.rules

import org.osada.GameHolder
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.reserveAtOpening
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Operation Bagration opened on turn 2 (reported 2026-10-15): BEGIN closed the briefing, but the
 * battle is released only once the map has loaded, and End Turn was live in between. With the army
 * still in reserve the ready-units confirm counted 0, so one click gave the Germans a free turn. The
 * player's save carried the proof: its opening checkpoint was already the German phase of turn 1.
 */
class OpeningOrdersTest : OgRulesTestHarness() {
    @BeforeTest
    fun setup() {
        installTestWorld()
    }

    @AfterTest
    fun teardown() {
        clearTestWorld()
        GameHolder.instance = null
    }

    private fun reserveUnit(owner: Player) =
        GameUnit(infantryEqid).apply {
            this.owner = owner.id
            player = owner
            isDeployed = false
            owner.addCoreUnit(this)
        }

    @Test
    fun noOrdersBeforeTheOpeningReleasesTheBattle() {
        val game = holderFor(world()).also { GameHolder.instance = it }
        game.gameStarted = true
        game.openingPending = true
        assertFalse(game.acceptsOrders, "BEGIN pressed, map still loading: End Turn and the map are closed")

        game.openingPending = false
        assertTrue(game.acceptsOrders, "released: the player commands")

        game.continueCampaignFlag = true
        assertFalse(game.acceptsOrders, "a decided battle takes no more orders")
    }

    @Test
    fun endTurnAsksWhileTheArmyIsStillInReserveAtTheOpening() {
        val map = world()
        GameHolder.instance = holderFor(map)
        reserveUnit(friendly)
        reserveUnit(friendly)
        assertEquals(2, map.reserveAtOpening(friendly), "nothing deployed on the first turn: ask")

        friendly.getCoreUnitList()[0].isDeployed = true
        assertEquals(1, map.reserveAtOpening(friendly), "part of the army still waiting: still ask")

        friendly.getCoreUnitList()[1].isDeployed = true
        assertEquals(0, map.reserveAtOpening(friendly), "everything deployed: the ordinary confirm only")
    }

    @Test
    fun laterInTheBattleATrayOfReservesIsRoutine() {
        val map = world()
        GameHolder.instance = holderFor(map)
        reserveUnit(friendly)

        val moved = place(map, infantryEqid, 2, 2, side = 0)
        moved.hasMoved = true
        assertEquals(0, map.reserveAtOpening(friendly), "the opening window closes with the first move")

        moved.hasMoved = false
        map.endTurn()
        map.endTurn()
        assertEquals(2, map.turn)
        assertEquals(0, map.reserveAtOpening(friendly), "turn 2 is not the opening")
    }
}
