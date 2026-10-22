package org.osada.rules

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.model.addPlayer
import org.osada.model.allocMap
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The logistics policy's version 4 (owner, 2026-10-22): airfields are supply sources while an air
 * corridor clear of known enemy air defence joins them to a map edge or a working city, port or
 * station (`rules/AirSupply`), and replacements cost less on a working supply facility.
 */
class AirSupplyTest : OgRulesTestHarness() {
    private val adEqid = 960
    private val pricedEqid = 961
    private var fogWasOff = false

    @BeforeTest
    fun setup() {
        installTestWorld()
        Equipment.putEquipment(
            adEqid,
            EquipmentData().apply {
                name = "AA Battery"
                uclass = UnitClass.AIR_DEFENCE.value
                target = UnitType.SOFT.value
                movmethod = MovMethod.TOWED.value
                movpoints = 2
                gunrange = 1
                airatk = 8
                ammo = 8
            },
        )
        Equipment.putEquipment(
            pricedEqid,
            EquipmentData().apply {
                name = "Rifle Regiment"
                uclass = UnitClass.INFANTRY.value
                target = UnitType.SOFT.value
                movmethod = MovMethod.LEG.value
                movpoints = 3
                ammo = 6
                cost = 100
            },
        )
        fogWasOff = uiSettings.noFOW
        uiSettings.noFOW = false
        ruleset()
    }

    @AfterTest
    fun teardown() {
        uiSettings.noFOW = fogWasOff
        clearTestWorld()
    }

    /** A 15x15 clear map with no city anywhere, so only the airfield can feed the centre. */
    private fun bigMap(): GameMap =
        GameMap()
            .apply {
                rows = 15
                cols = 15
                allocMap()
                addPlayer(friendly)
                addPlayer(hostile)
                currentPlayer = friendly
                for (r in 0 until rows) for (c in 0 until cols) map!![r][c].terrain = TerrainType.CLEAR.value
            }.also { GameHolder.instance = holderFor(it) }

    private fun airfield(
        map: GameMap,
        row: Int = CENTRE,
        col: Int = CENTRE,
    ): Hex =
        map.map!![row][col].apply {
            terrain = TerrainType.AIRFIELD.value
            owner = friendly.id
        }

    private fun seeAll(map: GameMap) = map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }

    /** Enemy AA batteries (reach 1) on every hex [ring] hexes from the centre. */
    private fun flakRing(
        map: GameMap,
        ring: Int,
    ) {
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                if (HexGeometry.distance(CENTRE, CENTRE, r, c) == ring) place(map, adEqid, r, c, 1)
            }
        }
    }

    @Test
    fun aFriendlyAirfieldIsASourceOnlyFromVersionFour() {
        val map = bigMap()
        val field = airfield(map)
        assertTrue(RegionalSupply.isSource(map, field, 0))
        assertFalse(RegionalSupply.isSource(map, field, 1), "never the enemy's")
        val unit = place(map, sapperEqid, CENTRE, CENTRE, 0).apply { ammo = 0 }
        val context = SupplyContextRules.getSupplyContext(map, unit)
        assertEquals(LogisticsPolicy.FACILITY_CEILING, context.deliveryCeiling)
        assertEquals(0, context.regionalRouteCost)

        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.FINITE_RESERVES)
        assertFalse(RegionalSupply.isSource(map, field, 0), "version 3 keeps airfields out")
    }

    @Test
    fun anUnflaggedHexOfAFriendlyFieldSuppliesToo() {
        val map = bigMap()
        airfield(map)
        val bare = map.map!![CENTRE][CENTRE + 1].apply { terrain = TerrainType.AIRFIELD.value }
        assertTrue(RegionalSupply.isSource(map, bare, 0))
    }

    @Test
    fun flakOverTheAirfieldClosesItAndAHiddenBatteryDoesNot() {
        val map = bigMap()
        val field = airfield(map)
        place(map, adEqid, CENTRE, CENTRE + 1, 1)
        assertTrue(RegionalSupply.isSource(map, field, 0), "an unseen battery closes nothing")

        seeAll(map)
        val unit = place(map, sapperEqid, CENTRE, CENTRE, 0).apply { ammo = 0 }
        assertFalse(RegionalSupply.isSource(map, field, 0))
        val context = SupplyContextRules.getSupplyContext(map, unit)
        assertTrue(context.airCorridorBlocked)
        assertTrue(context.deliveryCeiling!! < LogisticsPolicy.FACILITY_CEILING)
    }

    @Test
    fun aRingOfFlakCutsTheCorridorUnlessAFriendlyCityIsInside() {
        val map = bigMap()
        val field = airfield(map)
        flakRing(map, ring = 3)
        seeAll(map)
        assertFalse(AirSupply.coveredCells(map, 0)[CENTRE * map.cols + CENTRE], "the runway itself is clear")
        assertFalse(RegionalSupply.isSource(map, field, 0), "every way to the edge crosses the flak")

        map.map!![CENTRE][CENTRE - 1].apply {
            terrain = TerrainType.CITY.value
            owner = friendly.id
        }
        assertTrue(RegionalSupply.isSource(map, field, 0), "the corridor ends at a working city")
    }

    @Test
    fun replacementsCostLessOnASupplyFacility() {
        val map = bigMap()
        airfield(map)
        val inField = place(map, pricedEqid, 2, 2, 0)
        val onAirfield = place(map, pricedEqid, CENTRE, CENTRE, 0)
        val full = CostCalculator.reinforceCostPerStrength(inField, false)
        val discounted = CostCalculator.reinforceCostPerStrength(onAirfield, false)
        assertEquals((full * FacilityReplacements.PRICE_PERCENT + 99) / 100, discounted)
        assertTrue(discounted < full)
        assertEquals(
            20,
            SupplyContextRules.getSupplyContext(map, onAirfield.apply { ammo = 0 }).replacementDiscount,
        )

        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.FINITE_RESERVES)
        assertEquals(full, CostCalculator.reinforceCostPerStrength(onAirfield, false), "version 3: no discount")
    }

    private companion object {
        const val CENTRE = 7
    }
}
