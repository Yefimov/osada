package org.osada.rules

import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.model.GameMap
import org.osada.model.beginEngineering
import org.osada.model.moveUnit
import org.osada.model.setMoveRange
import org.osada.model.undoLastMove
import org.osada.rules.ruleset.RuleKey
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The logistics policy's source preparation on the production paths: construction finished by
 * `GameMap.endTurn` (`Engineering.complete`), capture by `moveUnit` and its Undo. Each of the
 * builder's turns costs two `endTurn` calls, the opponent's turn lying between them.
 */
class LogisticsIntegrationTest : OgRulesTestHarness() {
    @BeforeTest
    fun setup() {
        installTestWorld()
        ruleset(RuleKey.BUILD_AND_REPAIR to 1)
    }

    @AfterTest
    fun teardown() = clearTestWorld()

    private fun newMap(): GameMap = world(prestige = 100).also { GameHolder.instance = holderFor(it) }

    /** Ends the friendly turn and the hostile one after it: one full round, back to the builder. */
    private fun round(map: GameMap) {
        map.endTurn()
        map.endTurn()
    }

    /**
     * `Engineering.STATION` only sets the station flag -- it claims nothing -- so a station raised
     * on an unowned hex is an occupied unowned station and enters occupation preparation.
     */
    @Test
    fun aStationBuiltOnUnownedGroundPreparesThroughOccupation() {
        val map = newMap()
        val hex = map.map!![2][2].apply { rail = 1 }
        val sapper = place(map, sapperEqid, 2, 2, side = 0)
        map.beginEngineering(sapper, EngineeringWork.STATION)

        repeat(EngineeringWork.STATION.turns - 1) { round(map) }
        map.endTurn()
        assertTrue(hex.station, "built at the end of the builder's last turn")
        assertEquals(-1, hex.owner, "a station claims no ownership")
        assertFalse(RegionalSupply.isSource(map, hex, 0), "held, but still preparing")
        assertEquals(SupplyPreparation.Preparing(friendly.id, true), SupplyPreparation.preparing(map, hex, 0))

        map.endTurn()
        assertTrue(RegionalSupply.isSource(map, hex, 0), "operational from the builder's next turn start")
    }

    @Test
    fun aStationBuiltOnOwnGroundWorksAtOnce() {
        val map = newMap()
        val hex =
            map.map!![2][2].apply {
                rail = 1
                owner = friendly.id
            }
        val sapper = place(map, sapperEqid, 2, 2, side = 0)
        map.beginEngineering(sapper, EngineeringWork.STATION)

        repeat(EngineeringWork.STATION.turns - 1) { round(map) }
        map.endTurn()
        assertTrue(hex.station)
        assertTrue(RegionalSupply.isSource(map, hex, 0), "an owned station is no capture and needs no preparation")
    }

    /** A port is CLAIMED by `Engineering.claim`, so it is an owned source from its completion. */
    @Test
    fun aBuiltPortIsClaimedAndWorksAtOnce() {
        val map = newMap()
        map.map!![2][3].terrain = TerrainType.OCEAN.value
        val hex = map.map!![2][2]
        val sapper = place(map, sapperEqid, 2, 2, side = 0)
        map.beginEngineering(sapper, EngineeringWork.PORT)

        repeat(EngineeringWork.PORT.turns - 1) { round(map) }
        map.endTurn()
        assertEquals(TerrainType.PORT.value, hex.terrain)
        assertEquals(friendly.id, hex.owner)
        assertTrue(RegionalSupply.isSource(map, hex, 0), "claimed, not captured: no delay")
    }

    @Test
    fun aCaptureByMovePreparesAndUndoTakesThePreparationBack() {
        val map = newMap()
        val city =
            map.map!![2][4].apply {
                terrain = TerrainType.CITY.value
                owner = hostile.id
                flag = hostile.country
            }
        val rifles = place(map, infantryEqid, 2, 2, side = 0)
        map.setMoveRange(rifles)
        map.moveUnit(rifles, 2, 4)
        assertEquals(friendly.id, city.owner, "captured")
        assertEquals(friendly.id, city.supplyPrepPlayer)
        assertFalse(RegionalSupply.isSource(map, city, 0))

        map.undoLastMove()
        assertEquals(hostile.id, city.owner)
        assertEquals(-1, city.supplyPrepPlayer, "Undo takes the delay back with the capture")
        assertTrue(RegionalSupply.isSource(map, city, 1), "and the enemy's city works again")

        map.setMoveRange(rifles)
        map.moveUnit(rifles, 2, 4)
        map.endTurn()
        assertFalse(RegionalSupply.isSource(map, city, 0), "the enemy's turn start does not count")
        map.endTurn()
        assertTrue(RegionalSupply.isSource(map, city, 0), "the captor's next turn start does")
        assertNull(SupplyPreparation.preparing(map, city, 0))
    }
}
