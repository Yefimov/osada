package org.osada.rules

import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.model.GameMap
import org.osada.rules.ruleset.RuleKey
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** OSADA's regional supply (`rules/RegionalSupply`, schema 23): the route back to a source. */
class RegionalSupplyTest : OgRulesTestHarness() {
    private var fogWasOff = false

    @BeforeTest
    fun setup() {
        installTestWorld()
        fogWasOff = uiSettings.noFOW
        uiSettings.noFOW = false
    }

    @AfterTest
    fun teardown() {
        uiSettings.noFOW = fogWasOff
        clearTestWorld()
    }

    private fun city(
        map: GameMap,
        row: Int,
        col: Int,
        ownerId: Int = friendly.id,
    ) {
        map.map!![row][col].apply {
            terrain = TerrainType.CITY.value
            owner = ownerId
        }
    }

    private fun port(
        map: GameMap,
        row: Int,
        col: Int,
    ) = map.map!![row][col].apply {
        terrain = TerrainType.PORT.value
        owner = friendly.id
    }

    /**
     * A map's supply follows the port rule of the scenario that OWNS it, whichever battle is active
     * (antipattern review 2026-10-16, finding 3): the same map and hex used to flip from source to
     * non-source when `GameHolder` switched to a scenario with ports disabled.
     */
    @Test
    fun thePortRuleIsTheMapsOwnScenariosWhicheverGameIsActive() {
        val portsOn = holderFor(world())
        val portsOff = holderFor(world()).also { it.scenario!!.portsNoSupply = true }
        val supplyingMap = portsOn.scenario!!.map
        val closedMap = portsOff.scenario!!.map
        val supplyingPort = port(supplyingMap, 0, 3)
        val closedPort = port(closedMap, 0, 3)
        val onSupplyingPort = place(supplyingMap, sapperEqid, 0, 3, 0)
        val onClosedPort = place(closedMap, sapperEqid, 0, 3, 0)

        listOf(portsOn, portsOff, null).forEach { active ->
            GameHolder.instance = active
            val label = "active game: ${active?.let { if (it === portsOn) "ports on" else "ports off" } ?: "none"}"
            assertTrue(RegionalSupply.isSource(supplyingMap, supplyingPort, 0), label)
            assertFalse(RegionalSupply.isSource(closedMap, closedPort, 0), label)
            assertTrue(SupplyFacilities.inOrBesideCityOrPort(supplyingMap, onSupplyingPort), label)
            assertFalse(SupplyFacilities.inOrBesideCityOrPort(closedMap, onClosedPort), label)
        }
    }

    /** The scenario's authored option stays the authority: a later edit (a back-fill) is seen at once. */
    @Test
    fun theMapReadsTheScenariosOptionRatherThanACopyOfIt() {
        val game = holderFor(world())
        val map = game.scenario!!.map
        val hex = port(map, 0, 3)
        assertTrue(RegionalSupply.isSource(map, hex, 0))
        game.scenario!!.portsNoSupply = true
        assertFalse(RegionalSupply.isSource(map, hex, 0))
    }

    private fun seeEverything(map: GameMap) = map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }

    @Test
    fun standingOnOrNearAFriendlyCityIsFullSupply() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 0, 3)
        val onCity = place(map, sapperEqid, 0, 3, 0)
        assertEquals(RegionalSupply.Access(100, 0), RegionalSupply.access(map, onCity))
        val near = place(map, sapperEqid, 0, 0, 0)
        // Two clear hexes (2 each) and the city itself (1): within the free distance.
        assertEquals(5, RegionalSupply.routeCost(map, near))
        assertEquals(100, RegionalSupply.access(map, near).percent)
    }

    @Test
    fun aLongRouteLetsLessThrough() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 0, 7)
        val far = place(map, sapperEqid, 0, 0, 0)
        val cost = RegionalSupply.routeCost(map, far)!!
        assertEquals(13, cost, "six clear hexes and the city")
        assertEquals(
            100 - (13 - RegionalSupply.FULL_ACCESS_COST) * RegionalSupply.FADE_PERCENT_PER_COST,
            RegionalSupply.percentFor(cost),
        )
    }

    @Test
    fun noFriendlySourceLeavesOnlyTheEmergencyFloor() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 0, 2, ownerId = hostile.id)
        val unit = place(map, sapperEqid, 0, 0, 0)
        assertNull(RegionalSupply.routeCost(map, unit), "an enemy city feeds nobody here")
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, RegionalSupply.access(map, unit).percent)
    }

    @Test
    fun aKnownEnemyMakesTheRouteDearerAndARingCutsIt() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 4, 7)
        val unit = place(map, sapperEqid, 4, 3, 0)
        val clear = RegionalSupply.routeCost(map, unit)!!

        // Every shortest way from column 3 to column 7 crosses column 5 beside or on this hex.
        val raider = place(map, infantryEqid, 4, 5, 1)
        assertEquals(clear, RegionalSupply.routeCost(map, unit), "an enemy nobody has seen interdicts nothing")
        seeEverything(map)
        assertTrue(RegionalSupply.routeCost(map, unit)!! > clear, "a known enemy forces a dearer way round")

        map.map!![raider.getPos()!!.row][raider.getPos()!!.col].delUnit(raider)
        map.units.remove(raider)
        HexGeometry.getAdjacent(4, 3).forEach { place(map, infantryEqid, it.row, it.col, 1) }
        seeEverything(map)
        assertNull(RegionalSupply.routeCost(map, unit), "encircled")
    }

    @Test
    fun theRuleCapsGroundResupplyOnlyWhenSwitchedOn() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 0, 7, ownerId = hostile.id)
        val unit = place(map, sapperEqid, 4, 3, 0).apply { ammo = 0 }

        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        val local = SupplyRules.getResupplyValue(map, unit).ammo
        ruleset(RuleKey.REGIONAL_SUPPLY to 1)
        val regional = SupplyRules.getResupplyValue(map, unit).ammo
        assertTrue(regional < local, "cut off: $regional against $local")
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, SupplyContextRules.getSupplyContext(map, unit).regionalPercent)
    }

    /** The map overlay's whole-map field must say, hex for hex, what the per-formation search says
     *  -- on mixed terrain, with roads, impassable water, both sides' cities and known enemies. */
    @Test
    fun theWholeMapFieldAgreesWithTheRouteOfAFormationOnEveryHex() {
        val map = world()
        GameHolder.instance = holderFor(map)
        val terrains =
            listOf(
                TerrainType.CLEAR,
                TerrainType.FOREST,
                TerrainType.SWAMP,
                TerrainType.HILL,
                TerrainType.MOUNTAIN,
                TerrainType.OCEAN,
                TerrainType.CLEAR,
                TerrainType.CLEAR,
            )
        var seed = 17
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                seed = (seed * 1103 + 12345) % 65536
                map.map!![r][c].terrain = terrains[seed % terrains.size].value
                if (seed % 5 == 0) map.map!![r][c].road = 1
            }
        }
        city(map, 1, 6)
        city(map, 6, 1)
        city(map, 3, 3, ownerId = hostile.id)
        place(map, infantryEqid, 4, 4, 1)
        place(map, infantryEqid, 2, 5, 1)
        seeEverything(map)
        val field = RegionalSupply.costField(map, 0)
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                val hex = map.map!![r][c]
                if (hex.unit != null) continue
                val probe = place(map, sapperEqid, r, c, 0)
                val expected = RegionalSupply.routeCost(map, probe) ?: RegionalSupply.NO_ROUTE
                assertEquals(expected, field[r * map.cols + c], "hex $r,$c")
                hex.delUnit(probe)
                map.units.remove(probe)
            }
        }
    }

    @Test
    fun theFieldIgnoresEnemiesTheViewingSideHasNotSeen() {
        val map = world()
        GameHolder.instance = holderFor(map)
        city(map, 4, 7)
        val before = RegionalSupply.costField(map, 0)
        place(map, infantryEqid, 4, 5, 1)
        assertTrue(before.contentEquals(RegionalSupply.costField(map, 0)), "a hidden raider changes nothing")
        seeEverything(map)
        assertTrue(RegionalSupply.costField(map, 0)[4 * map.cols + 3] > before[4 * map.cols + 3])
    }
}
