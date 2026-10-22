package org.osada.rules

import org.osada.GameHolder
import org.osada.GameStateSerializer
import org.osada.RoadType
import org.osada.TerrainType
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.GameMap
import org.osada.model.Hex
import org.osada.restoreEngineering
import org.osada.rules.ruleset.ActiveRuleset
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import org.osada.rules.ruleset.RulesetDefaults
import org.osada.rules.ruleset.RulesetResolver
import org.osada.rules.ruleset.RulesetSource
import org.osada.ui.UnitActionPresenter
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The OSADA logistics policy, trial 1 (`rules/LogisticsPolicy`, `rules/SupplyPreparation`, schema 25). */
class LogisticsPolicyTest : OgRulesTestHarness() {
    @BeforeTest
    fun setup() {
        installTestWorld()
        ruleset()
    }

    @AfterTest
    fun teardown() {
        clearTestWorld()
    }

    private fun city(
        map: GameMap,
        row: Int,
        col: Int,
        ownerId: Int = friendly.id,
    ): Hex =
        map.map!![row][col].apply {
            terrain = TerrainType.CITY.value
            owner = ownerId
        }

    private fun newMap(): GameMap = world().also { GameHolder.instance = holderFor(it) }

    @Test
    fun osadaDefaultRunsTheLatestVersionAndAnOlderBlockReadsItAsOff() {
        assertEquals(LogisticsPolicyVersions.LATEST, RulesetDefaults.OSADA.getValue(RuleKey.LOGISTICS_POLICY))
        assertTrue(LogisticsPolicy.enabled())
        val before = RulesetDefaults.OSADA - RuleKey.LOGISTICS_POLICY
        val schema24 = RulesetResolver.fromEffective("old", "Old", RulesetSource.OSADA_DEFAULT, 24, before)
        assertEquals(0, schema24.effective(RuleKey.LOGISTICS_POLICY), "a pre-25 save keeps its old supply")
        ActiveRuleset.set(schema24)
        assertFalse(LogisticsPolicy.enabled())
        assertEquals(0, RulesetResolver.authorsVisionRule(RuleKey.LOGISTICS_POLICY).effective)
    }

    @Test
    fun thePolicyNeedsRegionalSupply() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        assertFalse(LogisticsPolicy.enabled())
        assertEquals(RuleKey.REGIONAL_SUPPLY, RuleKey.LOGISTICS_POLICY.requires)
    }

    /** 100 / 85 / 70, even with full regional access right beside the city. */
    @Test
    fun theDeliveryCeilingDependsOnWhereTheUnitStands() {
        val map = newMap()
        city(map, 3, 3)
        val inCity = place(map, sapperEqid, 3, 3, 0).apply { ammo = 0 }
        val besideOffRoad = place(map, sapperEqid, 3, 4, 0).apply { ammo = 0 }
        map.map!![2][3].road = RoadType.NORTH.value
        val besideOnRoad = place(map, sapperEqid, 2, 3, 0).apply { ammo = 0 }

        assertEquals(100, RegionalSupply.access(map, besideOffRoad).percent, "full regional access")
        assertEquals(100, SupplyContextRules.getSupplyContext(map, inCity).efficiencyPercent)
        // With no TerrainEx the local field factor is PM's flat 77%, already under the road's 85.
        val onRoad = SupplyContextRules.getSupplyContext(map, besideOnRoad)
        assertEquals(LogisticsPolicy.ROAD_FIELD_CEILING, onRoad.deliveryCeiling)
        assertEquals(77, onRoad.efficiencyPercent)
        val offRoad = SupplyContextRules.getSupplyContext(map, besideOffRoad)
        assertEquals(LogisticsPolicy.FIELD_CEILING, offRoad.deliveryCeiling)
        assertEquals(70, offRoad.efficiencyPercent, "the field ceiling, under the local 77%")
        // Six ammunition missing: 6, round(4.62) and round(4.2).
        assertEquals(6, SupplyRules.getResupplyValue(map, inCity).ammo)
        assertEquals(5, SupplyRules.getResupplyValue(map, besideOnRoad).ammo)
        assertEquals(4, SupplyRules.getResupplyValue(map, besideOffRoad).ammo)

        ruleset(RuleKey.LOGISTICS_POLICY to 0)
        assertEquals(5, SupplyRules.getResupplyValue(map, besideOffRoad).ammo, "without the policy: the local 77%")
        assertNull(SupplyContextRules.getSupplyContext(map, besideOffRoad).deliveryCeiling)
    }

    @Test
    fun aStrongerLocalPenaltyStillWins() {
        val map = newMap()
        city(map, 3, 3)
        val unit = place(map, sapperEqid, 3, 4, 0).apply { ammo = 0 }
        place(map, infantryEqid, 3, 5, 1)
        place(map, infantryEqid, 4, 5, 1)
        place(map, infantryEqid, 2, 5, 1)
        val context = SupplyContextRules.getSupplyContext(map, unit)
        // Three enemies alongside divide the local factor by 3, well under the 70% field ceiling.
        assertTrue(context.efficiencyPercent < LogisticsPolicy.FIELD_CEILING, "got ${context.efficiencyPercent}")
        assertEquals(LogisticsPolicy.FIELD_CEILING, context.deliveryCeiling)
    }

    @Test
    fun aConnectedDepotLiftsTheCeilingAndTheMovedBar() {
        val map = newMap()
        city(map, 0, 3)
        val depot = place(map, truckEqid, 2, 3, 0).apply { isScenarioDepot = true }
        val recipient =
            place(map, sapperEqid, 2, 4, 0).apply {
                ammo = 0
                hasMoved = true
            }
        assertTrue(LogisticsPolicy.depotConnected(map, depot))
        assertNotNull(DepotSupply.supplierFor(map, recipient))
        assertTrue(SupplyRules.canResupply(map, recipient), "a connected depot keeps OG's after-moving exception")
        val context = SupplyContextRules.getSupplyContext(map, recipient)
        assertEquals(SupplySource.DEPOT, context.source)
        assertEquals(RegionalSupply.access(map, recipient).percent, context.efficiencyPercent)
        assertEquals(6, SupplyRules.getResupplyValue(map, recipient).ammo, "no field ceiling beside the depot")
    }

    /** The action strip agrees with the rule: it used to block a moved formation beside a depot
     *  regardless (found by `scripts/verify/logistics-trial-probe.mjs`, 2026-10-21). */
    @Test
    fun theResupplyChipIsOfferedBesideAConnectedDepotAfterMoving() {
        // Version 2's connected-only depot; version 3's reserves are `LogisticsReservesTest`'s.
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT)
        val map = newMap()
        city(map, 0, 3)
        place(map, truckEqid, 2, 3, 0).apply { isScenarioDepot = true }
        val recipient =
            place(map, sapperEqid, 2, 4, 0).apply {
                ammo = 0
                hasMoved = true
            }
        val context = UnitActionContext(map, recipient, friendly)
        assertTrue(UnitActionAvailability.forAction(UnitActionId.RESUPPLY, context).enabled)

        city(map, 0, 3, ownerId = hostile.id)
        val cutOff = UnitActionAvailability.forAction(UnitActionId.RESUPPLY, context)
        assertFalse(cutOff.enabled, "a cut-off depot leaves the ordinary moved bar")
        assertTrue(cutOff.reasons.any { it.reason == ActionBlockReason.ALREADY_MOVED })
    }

    @Test
    fun aConnectedDepotDoesNotLiftTheRoutesOwnLimit() {
        // Version 2's connected-only depot; version 3's reserves are `LogisticsReservesTest`'s.
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT)
        val map = newMap()
        city(map, 0, 7)
        val depot = place(map, truckEqid, 4, 1, 0).apply { isScenarioDepot = true }
        val recipient = place(map, sapperEqid, 4, 0, 0).apply { ammo = 0 }
        assertTrue(LogisticsPolicy.depotConnected(map, depot))
        val access = RegionalSupply.access(map, recipient).percent
        assertTrue(access < 100, "a long route: $access")
        assertEquals(access, SupplyContextRules.getSupplyContext(map, recipient).efficiencyPercent)
    }

    @Test
    fun aCutOffDepotGivesNoHelp() {
        // Version 2's connected-only depot; version 3's reserves are `LogisticsReservesTest`'s.
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT)
        val map = newMap()
        city(map, 0, 3, ownerId = hostile.id)
        val depot = place(map, truckEqid, 4, 3, 0).apply { isScenarioDepot = true }
        val recipient =
            place(map, sapperEqid, 4, 4, 0).apply {
                ammo = 0
                hasMoved = true
            }
        assertFalse(LogisticsPolicy.depotConnected(map, depot))
        assertNull(DepotSupply.supplierFor(map, recipient))
        assertFalse(SupplyRules.canResupply(map, recipient), "ordinary rules: moved units do not resupply")
        recipient.hasMoved = false
        val context = SupplyContextRules.getSupplyContext(map, recipient)
        assertEquals(SupplySource.GROUND, context.source)
        assertTrue(context.depotCutOff)
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, context.efficiencyPercent)

        ruleset(RuleKey.LOGISTICS_POLICY to 0)
        assertNotNull(DepotSupply.supplierFor(map, recipient), "Author's Vision terms: OG's depot always serves")
    }

    @Test
    fun aCapturedCityWorksFromTheCaptorsNextTurnStart() {
        val map = newMap()
        val hex = city(map, 3, 3)
        SupplyPreparation.onCaptured(hex, friendly)
        assertFalse(RegionalSupply.isSource(map, hex, 0))
        assertEquals(SupplyPreparation.Preparing(friendly.id, false), SupplyPreparation.preparing(map, hex, 0))

        SupplyPreparation.beginTurn(map, hostile)
        assertFalse(RegionalSupply.isSource(map, hex, 0), "the enemy's turn does not count")
        SupplyPreparation.beginTurn(map, friendly)
        assertTrue(RegionalSupply.isSource(map, hex, 0))
        assertNull(SupplyPreparation.preparing(map, hex, 0))

        // Recapture restarts the delay, whoever owned it first.
        hex.owner = hostile.id
        SupplyPreparation.onCaptured(hex, hostile)
        assertFalse(RegionalSupply.isSource(map, hex, 1))
        SupplyPreparation.beginTurn(map, hostile)
        assertTrue(RegionalSupply.isSource(map, hex, 1))
    }

    /** The preparing line says the LOCAL source is inactive and names the share the hex gets now,
     *  so it cannot be read as "no supply here" (owner, 2026-10-21). */
    @Test
    fun thePreparingLineSeparatesTheInactiveSourceFromTheCurrentShare() {
        installEnglishUiBundleForTests()
        val map = newMap()
        val hex = city(map, 3, 3)
        SupplyPreparation.onCaptured(hex, friendly)
        val unit = place(map, sapperEqid, 3, 3, 0)
        val context = SupplyContextRules.getSupplyContext(map, unit)
        val line =
            UnitActionPresenter
                .supplyFactorLines(context)
                .map { it.text }
                .single { it.contains("not working yet") }
        assertTrue(line.contains("${context.efficiencyPercent}%"), line)
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, context.efficiencyPercent, "no other source on this map")
    }

    @Test
    fun aPreparingSourceDoesNotStopSupplyFromAnotherOne() {
        val map = newMap()
        val preparing = city(map, 3, 4)
        city(map, 3, 2)
        SupplyPreparation.onCaptured(preparing, friendly)
        val unit = place(map, sapperEqid, 3, 3, 0)
        assertEquals(100, RegionalSupply.access(map, unit).percent)
    }

    @Test
    fun anOccupiedStationNeedsContinuousHoldingUntilTheNextTurn() {
        val map = newMap()
        val station = map.map!![3][3].apply { this.station = true }
        val first = place(map, sapperEqid, 3, 3, 0)
        assertFalse(RegionalSupply.isSource(map, station, 0), "occupied this turn: preparing")
        assertEquals(SupplyPreparation.Preparing(friendly.id, true), SupplyPreparation.preparing(map, station, 0))

        SupplyPreparation.beginTurn(map, hostile)
        // A friendly swap during the enemy's turn is impossible; swap at the friendly turn instead.
        SupplyPreparation.beginTurn(map, friendly)
        assertTrue(RegionalSupply.isSource(map, station, 0))

        station.delUnit(first)
        place(map, infantryEqid, 3, 3, 0)
        SupplyPreparation.beginTurn(map, hostile)
        assertTrue(RegionalSupply.isSource(map, station, 0), "another friendly holder does not restart it")

        station.delUnit(station.unit!!)
        SupplyPreparation.beginTurn(map, friendly)
        place(map, sapperEqid, 3, 3, 0)
        assertFalse(RegionalSupply.isSource(map, station, 0), "found empty at a hand-over: reset")
    }

    @Test
    fun aBattleStartsWithItsHeldStationsOperational() {
        val map = newMap()
        val station = map.map!![3][3].apply { this.station = true }
        place(map, sapperEqid, 3, 3, 0)
        SupplyPreparation.initialize(map)
        assertTrue(RegionalSupply.isSource(map, station, 0))
    }

    @Test
    fun preparationSurvivesASave() {
        val hex =
            Hex(1, 2).apply {
                supplyPrepPlayer = 1
                stationHeldBySide = 0
            }
        val restored = Hex(1, 2)
        restoreEngineering(restored, reparse(GameStateSerializer.serializeHex(hex)))
        assertEquals(1, restored.supplyPrepPlayer)
        assertEquals(0, restored.stationHeldBySide)
        val plain = reparse(GameStateSerializer.serializeHex(Hex(1, 2)))
        assertEquals(js("undefined"), plain.supplyPrepPlayer, "nothing pending writes no key")
    }

    @Test
    fun theWholeMapViewAgreesWithTheUnitCard() {
        val map = newMap()
        city(map, 0, 3)
        map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }
        map.map!![4][4].road = RoadType.NORTH.value
        val view = HexSupply.View(map, 0)
        listOf(0 to 3, 1 to 3, 4 to 4, 6 to 6).forEach { (row, col) ->
            val unit = place(map, sapperEqid, row, col, 0)
            val card = SupplyContextRules.getSupplyContext(map, unit).efficiencyPercent
            assertEquals(card, HexSupply.read(view, row, col).percent, "hex $row,$col")
            map.map!![row][col].delUnit(unit)
        }
    }
}
