package org.osada.rules

import org.osada.GameHolder
import org.osada.GameStateDeserializer
import org.osada.GameStateSerializer
import org.osada.MovMethod
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.LogisticsEquipment
import org.osada.model.Player
import org.osada.model.ReserveRefit
import org.osada.model.addUnit
import org.osada.model.beginEngineering
import org.osada.model.moveUnit
import org.osada.model.parseCountryEquipment
import org.osada.model.reinforceUnit
import org.osada.model.restoreCoreUnitList
import org.osada.model.resupplyUnit
import org.osada.model.setMoveRange
import org.osada.model.undoLastMove
import org.osada.model.upgradeUnit
import org.osada.restoreEngineering
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import org.osada.ui.UnitActionPresenter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The logistics policy's finite reserves and the sapper-built depot (version 3,
 * `rules/LogisticsReserves`), on real Supply-tagged records built by `LogisticsEquipment` from an
 * authored catalogue and on the production paths: `resupplyUnit`, the round's automatic resupply in
 * `GameMap.endTurn`, `reinforceUnit`, `beginEngineering` and its completion, `moveUnit` and Undo,
 * the save writer and readers, the campaign roster and the between-battle refit.
 *
 * Numbers used below: a rifle division carries 8 ammunition, so a full load (10 RP) is 1.25 RP a
 * round; the tank's 8 rounds and 50 fuel make a round 1.25 RP and a litre 0.12 RP.
 */
class LogisticsReservesTest : OgRulesTestHarness() {
    private val horseSource = 970
    private val lorrySource = 971
    private val tabor = 900901
    private val lorry = 900902
    private val depotRecord = 899
    private val tankEqid = 960
    private val fileNumber = 21

    private val authored =
        """{"format":1,"variants":[
            {"eqid":$tabor,"source":$horseSource,"efiles":["eqp-test"],"kind":"horse","name":"Supply Tabor",
             "set":{"cost":8,"ammo":0}},
            {"eqid":$lorry,"source":$lorrySource,"efiles":["eqp-test"],"kind":"motor","name":"Supply Column",
             "set":{"cost":12,"ammo":0}}],"policyDepots":[$depotRecord]}"""

    private val countryFile =
        """{"indexes":{"unitclass":{"7":[$horseSource,$lorrySource]}},
            "parsehints":["name","uclass","movmethod","movpoints","cost","ammo","fuel","attr","attrEx","country","icon","grounddef","yearavailable","yearexpired"],
            "units":{"$horseSource":["Tabor",7,3,4,3,2,0,0,0,$fileNumber,"x.png",1,1914,1950],
                     "$lorrySource":["Lorry",7,2,7,5,0,40,0,0,$fileNumber,"y.png",1,1930,1950]}}"""

    @BeforeTest
    fun setup() {
        installTestWorld()
        installEnglishUiBundleForTests()
        LogisticsEquipment.installForTest(authored)
        Equipment.name = "eqp-test"
        Equipment.parseCountryEquipment(fileNumber, JSON.parse(countryFile))
        Equipment.putEquipment(
            depotRecord,
            EquipmentData().apply {
                name = "Supply Depot"
                uclass = UnitClass.FORTIFICATION.value
                grounddef = 4
            },
        )
        Equipment.putEquipment(
            tankEqid,
            EquipmentData().apply {
                name = "Tank Battalion"
                uclass = UnitClass.TANK.value
                target = UnitType.HARD.value
                movmethod = MovMethod.TRACKED.value
                movpoints = 6
                ammo = 8
                fuel = 50
            },
        )
        ruleset(RuleKey.BUILD_AND_REPAIR to 1)
    }

    @AfterTest
    fun teardown() {
        LogisticsEquipment.resetForTest()
        Equipment.name = ""
        clearTestWorld()
    }

    private fun newMap(): GameMap = world(prestige = 200).also { GameHolder.instance = holderFor(it) }

    private fun city(
        map: GameMap,
        row: Int,
        col: Int,
        ownerId: Int = friendly.id,
    ) = map.map!![row][col].apply {
        terrain = TerrainType.CITY.value
        owner = ownerId
    }

    private fun depot(
        map: GameMap,
        eqid: Int,
        row: Int,
        col: Int,
        stock: Int = LogisticsReserves.UNSET,
    ): GameUnit =
        GameUnit(eqid).apply {
            id = 500 + row * 10 + col
            owner = friendly.id
            player = friendly
            logisticsReserve = stock
            map.map!![row][col].setUnit(this)
            map.addUnit(this)
        }

    /** A rifle division with no ammunition that has already moved: no ordinary resupply, so the
     *  whole refill is reserve-funded (OG's depot exception). */
    private fun spentRifles(
        map: GameMap,
        row: Int,
        col: Int,
    ): GameUnit =
        place(map, infantryEqid, row, col, 0).apply {
            ammo = 0
            hasMoved = true
        }

    private fun round(map: GameMap) {
        map.endTurn()
        map.endTurn()
    }

    @Test
    fun capacitiesFollowTheKindAndPurchasedOrPlacedStockStartsFull() {
        val map = newMap()
        val light = depot(map, tabor, 2, 2)
        val motor = depot(map, lorry, 4, 4)
        val fixed = depot(map, depotRecord, 6, 6)
        assertEquals(LogisticsReserves.Kind.LIGHT, LogisticsReserves.kindOf(light))
        assertEquals(LogisticsReserves.Kind.MOTOR, LogisticsReserves.kindOf(motor))
        assertEquals(LogisticsReserves.Kind.STATIONARY, LogisticsReserves.kindOf(fixed))
        assertEquals(30, LogisticsReserves.reserve(light), "bought or placed: the full stock its price includes")
        assertEquals(60, LogisticsReserves.reserve(motor))
        assertEquals(120, LogisticsReserves.reserve(fixed))
        assertEquals(0, light.ammo, "its own weapon ammunition is not the reserve")
        val rifles = place(map, infantryEqid, 0, 0, 0)
        assertEquals(0, LogisticsReserves.capacity(rifles), "no reserve on an ordinary formation")
    }

    /** Ammunition and fuel are converted by the recipient's own capacities, rounded up once. */
    @Test
    fun theConversionWeighsAmmunitionAndFuelByCapacity() {
        val map = newMap()
        val column = depot(map, tabor, 2, 2)
        val tank =
            place(map, tankEqid, 2, 3, 0).apply {
                ammo = 4
                fuel = 30
                hasMoved = true
            }
        val plan = SupplyRules.resupplyPlan(map, tank)
        assertEquals(4, plan.supply.ammo)
        assertEquals(20, plan.supply.fuel)
        // 4 x 10/8 = 5 RP of ammunition, 20 x 6/50 = 2.4 RP of fuel: 7.4, charged 8.
        assertEquals(8, plan.charge)
        map.resupplyUnit(tank)
        assertEquals(22, LogisticsReserves.reserve(column))
        assertEquals(8, tank.ammo)
        assertEquals(50, tank.fuel, "never past capacity")
    }

    @Test
    fun recipientsShareOneReserveUntilItIsExhaustedWithPartialDelivery() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3, stock = 15)
        val first = spentRifles(map, 2, 3)
        val second = spentRifles(map, 4, 3)
        map.resupplyUnit(first)
        assertEquals(8, first.ammo)
        assertEquals(5, LogisticsReserves.reserve(column), "a full rifle load is 10 RP")

        val plan = SupplyRules.resupplyPlan(map, second)
        assertTrue(plan.limitedByStock)
        assertEquals(10, plan.wanted)
        assertEquals(5, plan.charge, "never more than is left")
        val context = SupplyContextRules.getSupplyContext(map, second)
        val text = UnitActionPresenter.supplyFactorLines(context).joinToString(" ") { it.text }
        assertTrue(text.contains("Limited by the depot's stock"), text)
        map.resupplyUnit(second)
        assertEquals(4, second.ammo, "half the stock it needed: half the rounds, rounded down")
        assertEquals(0, LogisticsReserves.reserve(column), "never negative")

        val third = spentRifles(map, 3, 4)
        assertNull(LogisticsReserves.supplierFor(map, third), "an empty depot helps nobody")
        assertFalse(SupplyRules.canResupply(map, third), "and a formation that moved waits")
        assertFalse(
            UnitActionAvailability.forAction(UnitActionId.RESUPPLY, UnitActionContext(map, third, friendly)).enabled,
        )
    }

    @Test
    fun previewsAndExplanationsSpendNothing() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3)
        val rifles = spentRifles(map, 3, 4)
        repeat(3) {
            SupplyRules.getResupplyValue(map, rifles)
            SupplyRules.getResupplyValue(map, rifles, full = true)
            SupplyContextRules.getSupplyContext(map, rifles)
            UnitActionAvailability.forAction(UnitActionId.RESUPPLY, UnitActionContext(map, rifles, friendly))
            UnitActionAvailability.all(UnitActionContext(map, rifles, friendly))
            HexSupply.read(HexSupply.View(map, 0), 3, 4)
            LogisticsReserves.terms(map, LogisticsReserves.Holder.OfUnit(column), 0)
        }
        assertEquals(LogisticsReserves.UNSET, column.logisticsReserve, "nothing was drawn")
        assertEquals(0, rifles.ammo)
    }

    /** The Resupply order and the round's automatic resupply charge the same delivery alike. */
    @Test
    fun manualAndAutomaticDeliveriesUseTheSameAccounting() {
        val manualMap = newMap()
        val manualColumn = depot(manualMap, tabor, 3, 3)
        val manualRifles = spentRifles(manualMap, 3, 4)
        manualMap.resupplyUnit(manualRifles)

        val autoMap = newMap()
        val autoColumn = depot(autoMap, tabor, 3, 3)
        val autoRifles = spentRifles(autoMap, 3, 4)
        round(autoMap)
        assertEquals(8, autoRifles.ammo, "refilled by the round's automatic resupply")
        assertEquals(20, LogisticsReserves.reserve(manualColumn))
        assertEquals(LogisticsReserves.reserve(manualColumn), LogisticsReserves.reserve(autoColumn))
        assertEquals(manualRifles.ammo, autoRifles.ammo)
    }

    @Test
    fun reinforcingBesideADepotChargesItsRefillToo() {
        Equipment.getEquipment(infantryEqid)!!.cost = 10
        val map = newMap()
        val column = depot(map, tabor, 3, 3)
        val rifles =
            place(map, infantryEqid, 3, 4, 0).apply {
                ammo = 0
                strength = 6
                hasMoved = true
            }
        map.reinforceUnit(rifles, false)
        assertEquals(8, rifles.ammo)
        assertEquals(20, LogisticsReserves.reserve(column), "the same accounting as Resupply")
    }

    /** The recipient's ordinary emergency share is free; only what the reserve adds is charged. */
    @Test
    fun theEmergencyShareIsNotChargedAndTheReserveMayExceedIt() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3)
        val rifles = place(map, infantryEqid, 3, 4, 0).apply { ammo = 0 }
        assertNull(RegionalSupply.routeCost(map, rifles), "no source anywhere: the 20% floor")
        val emergency = SupplyGain.mainGain(8, RegionalSupply.EMERGENCY_PERCENT / 100.0)
        val plan = SupplyRules.resupplyPlan(map, rifles)
        assertEquals(8, plan.supply.ammo, "a full refill from stock already at the depot")
        // The free 2 rounds are not charged: the other 6 cost 7.5 RP, so 8.
        assertEquals(2, emergency)
        assertEquals(8, plan.charge)
        map.resupplyUnit(rifles)
        assertEquals(22, LogisticsReserves.reserve(column))
    }

    @Test
    fun aDisconnectedDepotHelpsUntilEmptyThenOrdinarySupplyRemains() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3, stock = 10)
        assertFalse(LogisticsPolicy.depotConnected(map, column), "no source on the map")
        val moved = spentRifles(map, 3, 4)
        map.resupplyUnit(moved)
        assertEquals(8, moved.ammo, "helped after moving although cut off")
        assertEquals(0, LogisticsReserves.reserve(column))

        val idle = place(map, infantryEqid, 2, 3, 0).apply { ammo = 0 }
        val context = SupplyContextRules.getSupplyContext(map, idle)
        assertEquals(SupplySource.GROUND, context.source, "an empty depot is no depot")
        assertTrue(context.depotEmpty)
        val text = UnitActionPresenter.supplyFactorLines(context).joinToString(" ") { it.text }
        assertTrue(text.contains("is empty"), text)
        map.resupplyUnit(idle)
        assertEquals(2, idle.ammo, "ordinary emergency resupply, uncharged")
        assertEquals(0, LogisticsReserves.reserve(column))
    }

    @Test
    fun aConnectedDepotTakesItsIntakeOncePerOwnTurnAndACutOffOneNone() {
        val map = newMap()
        val source = city(map, 0, 3)
        val column = depot(map, tabor, 2, 3, stock = 5)
        val holder = LogisticsReserves.Holder.OfUnit(column)
        assertEquals(10, LogisticsReserves.terms(map, holder, 0).intake, "a light column: 10 at full quality")
        map.endTurn()
        assertEquals(5, LogisticsReserves.reserve(column), "the enemy's turn start brings nothing")
        map.endTurn()
        assertEquals(15, LogisticsReserves.reserve(column), "its own turn start does")

        source.owner = hostile.id
        assertFalse(LogisticsReserves.terms(map, holder, 0).connected)
        round(map)
        assertEquals(15, LogisticsReserves.reserve(column), "the emergency floor never replenishes")

        source.owner = friendly.id
        column.logisticsReserve = 28
        round(map)
        assertEquals(30, LogisticsReserves.reserve(column), "never past capacity")
    }

    /** Two depots alongside: the fuller one serves; a tie goes to the neighbour listed first. */
    @Test
    fun selectionAmongSeveralDepotsIsDeterministic() {
        val map = newMap()
        val rifles = spentRifles(map, 3, 3)
        val cells = HexGeometry.getAdjacent(3, 3)
        val early = depot(map, tabor, cells[0].row, cells[0].col, stock = 10)
        val late = depot(map, tabor, cells[3].row, cells[3].col, stock = 20)
        assertSame(late, (LogisticsReserves.supplierFor(map, rifles) as LogisticsReserves.Holder.OfUnit).unit)
        late.logisticsReserve = 10
        assertSame(early, (LogisticsReserves.supplierFor(map, rifles) as LogisticsReserves.Holder.OfUnit).unit)
    }

    // ---- The built depot ----------------------------------------------------------------------

    /** The road (0,3) city -> (1,3) -> (2,3) -> (3,3). */
    private fun roadToCity(map: GameMap) {
        city(map, 0, 3)
        layRoad(map, listOf(0 to 3, 1 to 3, 2 to 3, 3 to 3))
    }

    private fun build(
        map: GameMap,
        row: Int,
        col: Int,
    ): GameUnit {
        val sapper = place(map, sapperEqid, row, col, 0)
        assertTrue(EngineeringWork.DEPOT in Engineering.availableWork(sapper), "a road hex takes a depot")
        map.beginEngineering(sapper, EngineeringWork.DEPOT)
        assertEquals(200 - EngineeringWork.DEPOT.cost, friendly.prestige, "the ordinary prestige cost")
        repeat(EngineeringWork.DEPOT.turns - 1) { round(map) }
        map.endTurn()
        return sapper
    }

    @Test
    fun aDepotBuiltOnAConnectedRoadIsStockedAtCompletion() {
        val map = newMap()
        roadToCity(map)
        val hex = map.map!![3][3]
        build(map, 3, 3)
        assertEquals(friendly.id, hex.depotPlayer, "finished at the end of the builder's last turn")
        assertTrue(hex.depotStocked, "and stocked in the same hand-over")
        assertEquals(120, hex.depotReserve)
        assertFalse(RegionalSupply.isSource(map, hex, 0), "a storage point, never a source")

        val rifles = spentRifles(map, 3, 4)
        val text =
            UnitActionPresenter
                .supplyFactorLines(SupplyContextRules.getSupplyContext(map, rifles))
                .joinToString(" ") { it.text }
        assertTrue(text.contains("field depot's stock: 120 of 120"), text)
        map.resupplyUnit(rifles)
        assertEquals(8, rifles.ammo)
        assertEquals(110, hex.depotReserve)
    }

    /** Standing beside a road is no connection, and an unconnected depot is finished empty. */
    @Test
    fun aDepotBesideButNotOnTheRoadStartsEmptyAndIsStockedOnceConnected() {
        val map = newMap()
        roadToCity(map)
        // (2,4) carries a road bit pointing north, away from the road beside it at (2,3).
        val hex = map.map!![2][4].apply { road = 1 }
        build(map, 2, 4)
        assertEquals(friendly.id, hex.depotPlayer)
        assertFalse(hex.depotStocked, "no road edge joins it to the line")
        assertEquals(0, hex.depotReserve, "construction generates no supplies")
        assertTrue(LogisticsPolicy.depotConnected(map, map.map!![2][4].unit!!), "although the field route exists")

        layRoad(map, listOf(2 to 3, 2 to 4))
        map.endTurn()
        assertTrue(hex.depotStocked, "a usable road now: stocked at the next hand-over")
        assertEquals(120, hex.depotReserve)
    }

    @Test
    fun theInitialStockingNeverRepeats() {
        val map = newMap()
        roadToCity(map)
        val hex = map.map!![3][3]
        build(map, 3, 3)
        hex.depotReserve = 40

        // Cut the road at (1,3) and reconnect it.
        val road = map.map!![1][3].road
        map.map!![1][3].road = 0
        LogisticsReserves.stockNewDepots(map)
        map.map!![1][3].road = road
        LogisticsReserves.stockNewDepots(map)
        assertEquals(40, hex.depotReserve, "reconnection is no second stocking")

        // Save and reload the hex.
        val reloaded =
            org.osada.model
                .Hex(3, 3)
                .also { restoreEngineering(it, reparse(GameStateSerializer.serializeHex(hex))) }
        assertEquals(friendly.id, reloaded.depotPlayer)
        assertEquals(40, reloaded.depotReserve)
        assertTrue(reloaded.depotStocked, "the one-time stocking is saved")

        // An enemy's sapper-built depot, captured by a move and Undone, then taken for good.
        hex.depotPlayer = hostile.id
        map.map!![3][3].delUnit(map.map!![3][3].unit!!)
        val rifles = place(map, infantryEqid, 3, 5, 0)
        map.setMoveRange(rifles)
        map.moveUnit(rifles, 3, 3)
        assertEquals(friendly.id, hex.depotPlayer, "captured with its stock")
        map.undoLastMove()
        assertEquals(hostile.id, hex.depotPlayer, "Undo gives it back")
        map.setMoveRange(rifles)
        map.moveUnit(rifles, 3, 3)
        LogisticsReserves.stockNewDepots(map)
        assertEquals(40, hex.depotReserve, "a capture moves stock, never makes it")
    }

    @Test
    fun demolitionDestroysTheDepotAndRepairDoesNotBringItBack() {
        val map = newMap()
        roadToCity(map)
        val hex = map.map!![3][3]
        val sapper = build(map, 3, 3)
        round(map)
        assertTrue(EngineeringWork.RAZE in Engineering.availableWork(sapper))
        map.beginEngineering(sapper, EngineeringWork.RAZE)
        assertEquals(-1, hex.depotPlayer, "gone with its stock")
        assertEquals(0, hex.depotReserve)
        assertEquals(TerrainType.CLEAR.value, hex.terrain, "the ground under it is untouched")
        assertFalse(EngineeringWork.REPAIR in Engineering.availableWork(sapper), "nothing to repair")
    }

    @Test
    fun aDepotCannotBeBuiltOffTheRoadOrWithoutTheFiniteReserves() {
        val map = newMap()
        val sapper = place(map, sapperEqid, 5, 5, 0)
        assertFalse(EngineeringWork.DEPOT in Engineering.availableWork(sapper), "no road on the hex")
        map.map!![5][5].road = 1
        assertTrue(EngineeringWork.DEPOT in Engineering.availableWork(sapper))
        ruleset(
            RuleKey.BUILD_AND_REPAIR to 1,
            RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT,
        )
        assertFalse(EngineeringWork.DEPOT in Engineering.availableWork(sapper), "version 2 has no built depot")
    }

    // ---- Lifecycle of a depot formation ------------------------------------------------------

    @Test
    fun saveAndReloadKeepTheReserve() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3, stock = 12)
        val restored = GameStateDeserializer.deserializeUnit(reparse(GameStateSerializer.serializeUnit(column)))
        assertEquals(12, restored.logisticsReserve)
        val fresh = GameStateDeserializer.deserializeUnit(reparse(GameStateSerializer.serializeUnit(GameUnit(tabor))))
        assertEquals(LogisticsReserves.UNSET, fresh.logisticsReserve, "an untouched column saves no key")
    }

    /**
     * light -> motor -> light -> motor through the economy (`GameMap.upgradeUnit`, prestige and the
     * upgrade penalty): the reserve never grows, so no round trip buys stock.
     *
     * Prestige: 96 and 144 at cost 8 and 12; up = 144 x 1.2 - 96 = 76, down = 96 x 1.2 - 144 = -29.
     */
    @Test
    fun repeatedUpgradesThroughTheEconomyManufactureNoStock() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3, stock = 12)
        val steps =
            listOf(lorry, tabor, lorry).map { target ->
                assertTrue(map.upgradeUnit(column.id, target, -1), "upgrade to $target")
                friendly.prestige to LogisticsReserves.reserve(column)
            }
        assertEquals(listOf(124 to 12, 153 to 12, 77 to 12), steps, "prestige 200 -> 124 -> 153 -> 77; stock stays 12")
        assertEquals(60, LogisticsReserves.capacity(column))

        friendly.prestige = 1000
        val full = depot(map, tabor, 5, 5)
        listOf(lorry, tabor, lorry).forEach { assertTrue(map.upgradeUnit(full.id, it, -1), "full column to $it") }
        assertEquals(30, LogisticsReserves.reserve(full), "a full light column stays at its 30 through the cycle")
        val plain = place(map, horseSource, 6, 1, 0)
        assertTrue(map.upgradeUnit(plain.id, tabor, -1), "plain wagon to a column")
        assertEquals(0, LogisticsReserves.reserve(plain), "a plain wagon re-equipped as a column starts empty")
    }

    /**
     * A never-stocked built depot that gains its road DURING a turn is stocked at once by the
     * committed move, not at the next hand-over; Undo takes the stocking back, and previews never
     * stock it.
     */
    @Test
    fun aDepotConnectedByAMoveIsStockedAtOnceAndUndoTakesItBack() {
        val map = newMap()
        roadToCity(map)
        val hex = map.map!![3][3]
        // An enemy's finished depot, never stocked: its side has no source.
        LogisticsReserves.establish(hex, hostile.id)
        val rifles = place(map, infantryEqid, 3, 4, 0)
        SupplyContextRules.getSupplyContext(map, rifles)
        HexSupply.read(HexSupply.View(map, 0), 3, 3)
        assertFalse(hex.depotStocked, "previews stock nothing")

        map.setMoveRange(rifles)
        map.moveUnit(rifles, 3, 3)
        assertEquals(friendly.id, hex.depotPlayer, "taken by the move")
        assertTrue(hex.depotStocked, "connected by the captor's road: stocked now, mid-turn")
        assertEquals(120, hex.depotReserve)

        map.undoLastMove()
        assertEquals(hostile.id, hex.depotPlayer)
        assertFalse(hex.depotStocked, "Undo takes the stocking back with the capture")
        assertEquals(0, hex.depotReserve)

        map.setMoveRange(rifles)
        map.moveUnit(rifles, 3, 3)
        hex.depotReserve = 50
        map.endTurn()
        assertEquals(50, hex.depotReserve, "and the hand-over does not stock it a second time")
    }

    @Test
    fun aCampaignTransferCarriesTheReserveAndTheRefitRestoresIt() {
        val map = newMap()
        val column = depot(map, tabor, 3, 3, stock = 7).apply { isCore = true }
        // The campaign roster's own, smaller shape.
        val saved = reparse(GameStateSerializer.serializeCoreUnit(column))
        saved.isDeployed = false
        val next = newMap()
        val player =
            Player().apply {
                id = 0
                side = 0
            }
        next.restoreCoreUnitList(player, listOf(saved))
        val carried = player.getCoreUnitList().single()
        assertEquals(7, LogisticsReserves.reserve(carried), "into the next battle as it ended the last")
        assertTrue(ReserveRefit.quote(carried).needsSupply)
        ReserveRefit.refit(player, carried)
        assertEquals(30, LogisticsReserves.reserve(carried), "restored with ammunition and fuel between battles")
    }

    /** Version 2 and Author's Vision keep their behaviour: no reserve is ever drawn. */
    @Test
    fun olderPolicyVersionsDrawNothing() {
        listOf(LogisticsPolicyVersions.INTERDICTION_GRADIENT, 0).forEach { version ->
            ruleset(RuleKey.LOGISTICS_POLICY to version)
            val map = newMap()
            city(map, 0, 3)
            val column = depot(map, tabor, 2, 3)
            val rifles = spentRifles(map, 2, 4)
            map.resupplyUnit(rifles)
            assertTrue(rifles.ammo > 0, "version $version: the depot still helps")
            assertEquals(LogisticsReserves.UNSET, column.logisticsReserve, "version $version: nothing drawn")
            assertNotNull(DepotSupply.supplierFor(map, rifles))
        }
    }
}
