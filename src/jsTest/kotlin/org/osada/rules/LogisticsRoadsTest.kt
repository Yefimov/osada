package org.osada.rules

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.RoadType
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.addPlayer
import org.osada.model.allocMap
import org.osada.model.beginEngineering
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Logistics policy version 2, roads and interdiction together (owner, 2026-10-21): edge-connected
 * roads (`rules/RoadNetwork`), physical occupation against projected interdiction, and crossings
 * through the real engineering rules. Small deterministic comparisons, not balance proofs; resource
 * gains are measured as well as percentages, since rounding and the minimum of one hide
 * differences on small capacities.
 */
class LogisticsRoadsTest : OgRulesTestHarness() {
    private val noZocEqid = 960
    private var fogWasOff = false

    @BeforeTest
    fun setup() {
        installTestWorld()
        Equipment.putEquipment(
            noZocEqid,
            EquipmentData().apply {
                name = "Cavalry Screen"
                uclass = UnitClass.RECON.value
                movmethod = MovMethod.LEG.value
                movpoints = 6
                attr2 = 64
            },
        )
        fogWasOff = uiSettings.noFOW
        uiSettings.noFOW = false
        ruleset(RuleKey.BUILD_AND_REPAIR to 1)
    }

    @AfterTest
    fun teardown() {
        uiSettings.noFOW = fogWasOff
        clearTestWorld()
    }

    private fun bigMap(): GameMap =
        GameMap()
            .apply {
                rows = 13
                cols = 13
                allocMap()
                friendly.prestige = 500
                addPlayer(friendly)
                addPlayer(hostile)
                currentPlayer = friendly
                for (r in 0 until rows) for (c in 0 until cols) map!![r][c].terrain = TerrainType.CLEAR.value
            }.also { GameHolder.instance = holderFor(it) }

    private fun city(
        map: GameMap,
        row: Int,
        col: Int,
    ) = map.map!![row][col].apply {
        terrain = TerrainType.CITY.value
        owner = friendly.id
    }

    private fun seeAll(map: GameMap) = map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }

    private fun row(
        r: Int,
        cols: IntRange,
    ) = cols.map { r to it }

    private fun entry(
        map: GameMap,
        from: Pair<Int, Int>,
        to: Pair<Int, Int>,
    ) = RegionalSupply.entryCost(map, from.first, from.second, to.first, to.second, SupplyInterdiction.forSide(map, 0))

    /** Secure road against off-road: route, share, and the ammunition actually gained. */
    @Test
    fun aSecureRoadDeliversMoreThanTheFieldBesideIt() {
        val map = bigMap()
        layRoad(map, row(6, 0..10))
        city(map, 6, 10)
        val onRoad = place(map, riflemanEqid, 6, 1, 0).apply { ammo = 0 }
        val offRoad = place(map, riflemanEqid, 10, 1, 0).apply { ammo = 0 }
        val roadCost = RegionalSupply.routeCost(map, onRoad)!!
        val fieldCost = RegionalSupply.routeCost(map, offRoad)
        assertTrue(fieldCost == null || fieldCost > roadCost, "road $roadCost, field $fieldCost")
        val roadShare = SupplyContextRules.getSupplyContext(map, onRoad).efficiencyPercent
        val fieldShare = SupplyContextRules.getSupplyContext(map, offRoad).efficiencyPercent
        val roadGain = SupplyRules.getResupplyValue(map, onRoad).ammo
        val fieldGain = SupplyRules.getResupplyValue(map, offRoad).ammo
        assertTrue(roadShare > fieldShare, "share: road $roadShare, field $fieldShare")
        assertTrue(roadGain > fieldGain, "ammo of 8: road +$roadGain, field +$fieldGain")
    }

    /** A road bit that points elsewhere is not a crossing from this side. */
    @Test
    fun aRoadInTheEnteredHexIsNotAutomaticallyACrossing() {
        val map = bigMap()
        layRoad(map, listOf(5 to 6, 6 to 6, 7 to 6)) // a north-south road
        val clear = entry(map, 6 to 4, 6 to 5)!!
        assertEquals(clear, entry(map, 6 to 5, 6 to 6), "entering the road from the side pays the terrain")
        assertTrue(entry(map, 5 to 6, 6 to 6)!! < clear, "along the road it is a road")

        ruleset(RuleKey.BUILD_AND_REPAIR to 1, RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.TRIAL_ONE)
        assertTrue(entry(map, 6 to 5, 6 to 6)!! < clear, "version 1 kept the any-bit road from every side")
    }

    /** The two imported shapes the audit found: one-sided chains, and rail with no direction data. */
    @Test
    fun oneSidedChainsAndDirectionlessRailFollowTheLine() {
        val map = bigMap()
        // forward8's shape: each hex points onward only.
        listOf(3 to 2, 4 to 2, 5 to 2).forEach { (r, c) -> map.map!![r][c].road = RoadType.SOUTH.value }
        val clear = entry(map, 4 to 1, 4 to 2)!!
        assertTrue(entry(map, 3 to 2, 4 to 2)!! < clear, "the hex behind points at this one")
        assertTrue(entry(map, 5 to 2, 4 to 2)!! < clear, "this hex points at the one it is entered from")
        // KAISER/GCE: rail 187 on every rail hex.
        listOf(8 to 8, 9 to 8).forEach { (r, c) -> map.map!![r][c].rail = 187 }
        assertTrue(entry(map, 8 to 8, 9 to 8)!! < clear, "rail to rail")
        assertEquals(clear, entry(map, 9 to 7, 9 to 8), "off the line, the flag gives no crossing")
    }

    /** A visible No-ZOC formation on the road blocks its hex but projects nothing; there is a detour. */
    @Test
    fun anOccupiedRoadIsBlockedAndTheRouteDetours() {
        val map = bigMap()
        layRoad(map, row(6, 1..9))
        city(map, 6, 9)
        val unit = place(map, sapperEqid, 6, 1, 0)
        val clear = RegionalSupply.routeCost(map, unit)!!
        place(map, noZocEqid, 6, 5, 1)
        seeAll(map)
        val interdiction = SupplyInterdiction.forSide(map, 0)
        assertTrue(6 * map.cols + 5 in interdiction.blocked, "physically occupied")
        assertTrue(interdiction.surcharge.all { it == 0 }, "but a No-ZOC formation projects nothing")
        val routed = RegionalSupply.routeCost(map, unit)
        assertNotNull(routed, "a detour exists")
        assertTrue(routed > clear, "and costs more: $routed vs $clear")

        ruleset(RuleKey.BUILD_AND_REPAIR to 1, RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.TRIAL_ONE)
        assertEquals(clear, RegionalSupply.routeCost(map, unit), "version 1 ignored a No-ZOC formation entirely")
    }

    /** Removing the enemy removes its interdiction; a road it crossed is not damaged. */
    @Test
    fun interdictionLastsOnlyWhileTheEnemyIsThere() {
        val map = bigMap()
        layRoad(map, row(6, 1..9))
        city(map, 6, 9)
        val masks = (1..9).map { map.map!![6][it].road }
        val unit = place(map, sapperEqid, 6, 1, 0)
        val clear = RegionalSupply.routeCost(map, unit)!!
        val raider = place(map, infantryEqid, 5, 5, 1)
        seeAll(map)
        assertTrue((RegionalSupply.routeCost(map, unit) ?: RegionalSupply.NO_ROUTE) > clear, "interdicted")
        map.map!![5][5].delUnit(raider)
        map.units.remove(raider)
        assertEquals(clear, RegionalSupply.routeCost(map, unit))
        assertEquals(masks, (1..9).map { map.map!![6][it].road }, "no road changed")
    }

    /** One enemy forces a meaningful detour; a threatened corridor is worse than a secure one;
     *  several enemies seriously disrupt; distant overlap does not floor the whole battlefield. */
    @Test
    fun theGradientShapesRoutesWithoutFlooringTheMap() {
        val map = bigMap()
        layRoad(map, row(6, 0..12))
        city(map, 6, 12)
        val unit = place(map, sapperEqid, 6, 4, 0)
        val secure = RegionalSupply.access(map, unit).percent
        val one = place(map, infantryEqid, 5, 8, 1)
        seeAll(map)
        val threatened = RegionalSupply.access(map, unit).percent
        assertTrue(threatened < secure, "threatened $threatened < secure $secure")
        listOf(7 to 8, 6 to 9).forEach { (r, c) -> place(map, infantryEqid, r, c, 1) }
        seeAll(map)
        val disrupted = RegionalSupply.access(map, unit).percent
        assertTrue(disrupted <= secure - 30, "three enemies across the corridor: $disrupted vs $secure")
        map.map!![5][8].delUnit(one)

        // Four enemies in the far corners of a map with a city in the middle.
        val wide = bigMap()
        city(wide, 6, 6)
        listOf(0 to 0, 0 to 12, 12 to 0, 12 to 12).forEach { (r, c) -> place(wide, infantryEqid, r, c, 1) }
        seeAll(wide)
        val field = RegionalSupply.costField(wide, 0)
        val floored = field.count { it == RegionalSupply.NO_ROUTE }
        assertTrue(floored <= field.size / 4, "only $floored of ${field.size} hexes out of reach")
    }

    /** Ordinary movement ZOC is untouched by a supply search. */
    @Test
    fun movementZocIsUnchanged() {
        val map = bigMap()
        city(map, 6, 9)
        place(map, infantryEqid, 6, 5, 1)
        val screen = place(map, noZocEqid, 3, 3, 1)
        GameRules.setZOCRange(map, screen, true)
        seeAll(map)
        val before = map.map!!.flatMap { r -> r.map { it.isZOC(1) } }
        RegionalSupply.costField(map, 0)
        RegionalSupply.routeCost(map, place(map, sapperEqid, 6, 1, 0))
        assertEquals(before, map.map!!.flatMap { r -> r.map { it.isZOC(1) } })
        assertFalse(HexGeometry.getAdjacent(3, 3).any { map.map!![it.row][it.col].isZOC(1) }, "No ZOC stays No ZOC")
    }

    /** A bridge blown by engineers and repaired again, through `Engineering`. */
    @Test
    fun aBlownCrossingIsDearerAndARepairedOneIsNot() {
        val map = bigMap()
        (0 until map.rows).forEach { map.map!![it][6].terrain = TerrainType.RIVER.value }
        layRoad(map, row(6, 1..10))
        city(map, 6, 10)
        val unit = place(map, sapperEqid, 6, 1, 0)
        val bridged = RegionalSupply.routeCost(map, unit)!!
        val sapper = place(map, sapperEqid, 6, 6, 0)

        map.beginEngineering(sapper, EngineeringWork.BLOW_BRIDGE)
        if (map.map!![6][6].road != 0) repeat(2) { map.endTurn() }
        assertEquals(0, map.map!![6][6].road, "the bridge is down")
        val blown = RegionalSupply.routeCost(map, unit)
        assertTrue(blown == null || blown > bridged, "blown $blown vs bridged $bridged")

        repeat(2) { map.endTurn() }
        map.beginEngineering(sapper, EngineeringWork.REPAIR)
        repeat(EngineeringWork.REPAIR.turns + 1) { repeat(2) { map.endTurn() } }
        assertTrue(map.map!![6][6].road != 0, "repaired")
        assertEquals(bridged, RegionalSupply.routeCost(map, unit), "the crossing carries the road again")
        assertNull(SupplyPreparation.preparing(map, map.map!![6][10], 0))
    }
}
