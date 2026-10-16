package org.osada.rules

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.model.EfileConfig
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Supply
import org.osada.model.TerrainEx
import org.osada.model.Transport
import org.osada.model.resupply
import org.osada.model.resupplyUnit
import org.osada.rules.ruleset.RuleKey
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Resupply never overfills (supply review 2026-10-16): the action is offered when ANY of a unit's
 * four stocks is short, so each stock must be judged on its own -- a full one gains nothing, a
 * short one never gains past its capacity, and a stock authored or saved above capacity is never
 * cut. `SupplyRules.computeResupplyValue` used to give every main stock PM's minimum of one point
 * regardless, and the air/naval branch could hand back a negative delta.
 */
class SupplyOverfillTest : OgRulesTestHarness() {
    private val motorRifleEqid = 1301
    private val lorryEqid = 1302
    private val destroyerEqid = 1303
    private val noFuelEqid = 1304

    @BeforeTest
    fun setup() {
        installTestWorld()
        // Regional supply and the flat off-city factor would only shrink the numbers below; these
        // tests are about the caps, so the local factor is full on clear ground.
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        Equipment.putEquipment(
            motorRifleEqid,
            EquipmentData().apply {
                name = "Motor Rifles"
                uclass = UnitClass.INFANTRY.value
                target = UnitType.SOFT.value
                movmethod = MovMethod.LEG.value
                movpoints = 4
                ammo = 8
                fuel = 40
            },
        )
        Equipment.putEquipment(
            lorryEqid,
            EquipmentData().apply {
                name = "Lorry"
                uclass = UnitClass.GROUND_TRANSPORT.value
                movmethod = MovMethod.WHEELED.value
                movpoints = 8
                ammo = 2
                fuel = 50
            },
        )
        Equipment.putEquipment(
            destroyerEqid,
            EquipmentData().apply {
                name = "Destroyer"
                uclass = UnitClass.DESTROYER.value
                movpoints = 8
                ammo = 10
                fuel = 60
            },
        )
        Equipment.putEquipment(
            noFuelEqid,
            EquipmentData().apply {
                name = "Rifle Company"
                uclass = UnitClass.INFANTRY.value
                movmethod = MovMethod.LEG.value
                movpoints = 3
                ammo = 6
                fuel = 0
            },
        )
    }

    @AfterTest
    fun teardown() {
        clearTestWorld()
    }

    /** A clear map with every terrain factor at 100%, so a gain equals the shortfall. */
    private fun fullFactorWorld(): GameMap {
        TerrainEx.setForTest(emptyMap(), supplyFactorMap = mapOf(TerrainType.CLEAR.value to 100))
        val map = world()
        GameHolder.instance = holderFor(map)
        return map
    }

    private fun rifles(
        map: GameMap,
        ammo: Int,
        fuel: Int,
    ): GameUnit =
        place(map, motorRifleEqid, 3, 3, 0).apply {
            this.ammo = ammo
            this.fuel = fuel
        }

    private fun withLorry(
        unit: GameUnit,
        ammo: Int,
        fuel: Int,
    ): GameUnit =
        unit.apply {
            transport =
                Transport(lorryEqid).apply {
                    this.ammo = ammo
                    this.fuel = fuel
                }
        }

    private fun assertSupply(
        expected: Supply,
        actual: Supply,
        message: String,
    ) = assertEquals(
        listOf(expected.ammo, expected.fuel, expected.transportAmmo, expected.transportFuel),
        listOf(actual.ammo, actual.fuel, actual.transportAmmo, actual.transportFuel),
        message,
    )

    @Test
    fun fullAmmunitionGainsNothingWhenOnlyFuelIsShort() {
        val map = fullFactorWorld()
        val unit = rifles(map, ammo = 8, fuel = 10)
        assertSupply(Supply(0, 30, 0, 0), SupplyRules.getResupplyValue(map, unit), "fuel only")
    }

    @Test
    fun fullFuelGainsNothingWhenOnlyAmmunitionIsShort() {
        val map = fullFactorWorld()
        val unit = rifles(map, ammo = 3, fuel = 40)
        assertSupply(Supply(5, 0, 0, 0), SupplyRules.getResupplyValue(map, unit), "ammunition only")
    }

    @Test
    fun aTransportOnlyShortageLeavesFullMainStocksAlone() {
        val map = fullFactorWorld()
        val unit = withLorry(rifles(map, ammo = 8, fuel = 40), ammo = 2, fuel = 20)
        assertSupply(Supply(0, 0, 0, 30), SupplyRules.getResupplyValue(map, unit), "the lorry's fuel only")

        map.resupplyUnit(unit)
        assertEquals(8, unit.ammo)
        assertEquals(40, unit.fuel)
        assertEquals(50, unit.transport!!.fuel)
    }

    @Test
    fun aZeroCapacityStockNeverGains() {
        val map = fullFactorWorld()
        val unit = place(map, noFuelEqid, 3, 3, 0).apply { ammo = 2 }
        assertSupply(Supply(4, 0, 0, 0), SupplyRules.getResupplyValue(map, unit), "no fuel tank to fill")
    }

    @Test
    fun aOnePointDeficitGainsExactlyOnePoint() {
        val map = fullFactorWorld()
        val unit = rifles(map, ammo = 7, fuel = 40)
        assertSupply(Supply(1, 0, 0, 0), SupplyRules.getResupplyValue(map, unit), "full factor")

        // Poor ground: the minimum of one still applies to the stock that is short, and to it alone.
        TerrainEx.setForTest(emptyMap(), supplyFactorMap = mapOf(TerrainType.CLEAR.value to 10))
        assertSupply(Supply(1, 0, 0, 0), SupplyRules.getResupplyValue(map, unit), "10% factor")
    }

    @Test
    fun capacitiesIncludeAttachments() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0, RuleKey.ATTACHMENTS to 1)
        EfileConfig.setForTest(
            attachmentConfigValue =
                EfileConfig.AttachmentConfig(
                    armyCost = true,
                    minFuel = 0,
                    minMove = 0,
                    factorDefaultPct = 10,
                    minCostDefault = 20,
                    slots =
                        mapOf(
                            Attachments.SLOT_SUPPORT_AMMO to
                                EfileConfig.AttachmentSlot(
                                    "Support",
                                    disabled = false,
                                    bonus = 3,
                                    penalty = 0,
                                    minCost = 30,
                                    factCost = 10,
                                    penaltyType = 0,
                                ),
                        ),
                ),
        )
        val map = fullFactorWorld()
        val unit =
            rifles(map, ammo = 8, fuel = 40).apply {
                authoredAttachmentIds =
                    listOf(Attachments.SLOT_SUPPORT_AMMO)
            }
        val capacity = SupplyRules.maxAmmo(unit)
        assertNotEquals(8, capacity, "the attachment changes the ammunition capacity")
        assertSupply(
            Supply(capacity - 8, 0, 0, 0),
            SupplyRules.getResupplyValue(map, unit),
            "up to the fitted capacity",
        )

        map.resupplyUnit(unit)
        assertEquals(capacity, unit.ammo)
    }

    @Test
    fun aStockAboveCapacityIsNeitherToppedUpNorCut() {
        val map = fullFactorWorld()
        val unit = rifles(map, ammo = 11, fuel = 20)
        assertSupply(Supply(0, 20, 0, 0), SupplyRules.getResupplyValue(map, unit), "authored overstock")
        map.resupplyUnit(unit)
        assertEquals(11, unit.ammo, "kept, not repaired down to capacity")
        assertEquals(40, unit.fuel)

        // The naval branch used to subtract: 12 of 10 shells came back as -2 when fuel was short.
        val ship =
            place(map, destroyerEqid, 5, 5, 0).apply {
                ammo = 12
                fuel = 30
            }
        assertSupply(Supply(0, 30, 0, 0), SupplyRules.getResupplyValue(map, ship), "no negative delta")
        map.resupplyUnit(ship)
        assertEquals(12, ship.ammo)
        assertEquals(60, ship.fuel)
    }

    @Test
    fun whatThePreviewShowsIsWhatIsApplied() {
        val map = fullFactorWorld()
        TerrainEx.setForTest(emptyMap(), supplyFactorMap = mapOf(TerrainType.CLEAR.value to 60))
        val unit = withLorry(rifles(map, ammo = 1, fuel = 39), ammo = 0, fuel = 50)
        val before = listOf(unit.ammo, unit.fuel, unit.transport!!.ammo, unit.transport!!.fuel)
        val preview = SupplyRules.getResupplyValue(map, unit)

        val applied = map.resupplyUnit(unit)
        val after = listOf(unit.ammo, unit.fuel, unit.transport!!.ammo, unit.transport!!.fuel)
        assertSupply(preview, applied, "the action applies the previewed value")
        assertEquals(
            listOf(preview.ammo, preview.fuel, preview.transportAmmo, preview.transportFuel),
            after.zip(before) { a, b -> a - b },
            "and the stocks move by exactly that much",
        )
        assertEquals(0, preview.transportFuel, "the full lorry tank gains nothing")
        assertEquals(1, preview.fuel, "a one-point fuel shortfall gains one")
    }

    @Test
    fun applyingASupplyIsCappedEvenIfACallerOverstates() {
        val unit = withLorry(rifles(fullFactorWorld(), ammo = 7, fuel = 40), ammo = 2, fuel = 49)
        unit.resupply(Supply(5, 5, 5, 5))
        assertEquals(listOf(8, 40, 2, 50), listOf(unit.ammo, unit.fuel, unit.transport!!.ammo, unit.transport!!.fuel))
    }

    @Test
    fun automaticSupplyAtTheRoundRespectsTheCaps() {
        val map = fullFactorWorld()
        map.map!![3][3].terrain = TerrainType.CITY.value
        TerrainEx.setForTest(emptyMap(), supplyFactorMap = mapOf(TerrainType.CITY.value to 100))
        val unit = withLorry(rifles(map, ammo = 8, fuel = 40), ammo = 2, fuel = 10)
        assertSupply(Supply(0, 0, 0, 40), SupplyRules.getResupplyValue(map, unit, full = true), "automatic preview")

        map.endTurn()
        map.endTurn()
        assertEquals(listOf(8, 40, 2, 50), listOf(unit.ammo, unit.fuel, unit.transport!!.ammo, unit.transport!!.fuel))
    }

    @Test
    fun aDepotStillRefillsInFull() {
        Equipment.putEquipment(
            1305,
            EquipmentData().apply {
                name = "Supply Column"
                uclass = UnitClass.GROUND_TRANSPORT.value
                movpoints = 6
                ammo = 4
            },
        )
        // Poor ground, which the depot ignores.
        TerrainEx.setForTest(emptyMap(), supplyFactorMap = mapOf(TerrainType.CLEAR.value to 20))
        val map = world()
        GameHolder.instance = holderFor(map)
        place(map, 1305, 3, 4, 0).isScenarioDepot = true
        val unit = rifles(map, ammo = 0, fuel = 40)
        assertSupply(Supply(8, 0, 0, 0), SupplyRules.getResupplyValue(map, unit), "full refill, full fuel untouched")
    }
}
