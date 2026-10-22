package org.osada.rules

import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.ATTR_EX_MASK_SUPPLY_UNIT
import org.osada.model.ATTR_MASK_NO_AI_BUY
import org.osada.model.Equipment
import org.osada.model.EquipmentCountryIndex
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.LogisticsEquipment
import org.osada.model.addUnit
import org.osada.model.applyAvailabilityFilter
import org.osada.model.isAiPurchasable
import org.osada.model.isPurchasableGroundTransport
import org.osada.model.parseCountryEquipment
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
import kotlin.test.assertTrue

/**
 * OSADA's logistics equipment (`model/LogisticsEquipment`, `osada-logistics.json`): an authored
 * supply column built from a real transport row, bought and deployed as a formation of its own,
 * helping a real recipient only while connected. Uses an actual newly authored Supply-tagged record,
 * not a scenario depot designation.
 */
class LogisticsEquipmentTest : OgRulesTestHarness() {
    private val sourceEqid = 970
    private val variantEqid = 900901
    private val depotRecordEqid = 899
    private val fileNumber = 21

    private val authored =
        """{"format":1,"variants":[{"eqid":$variantEqid,"source":$sourceEqid,"efiles":["eqp-test"],
            "kind":"horse","name":"Supply Tabor","set":{"cost":8,"ammo":0}}],"policyDepots":[$depotRecordEqid]}"""

    /** One country file holding a plain horse wagon, the shape `parseCountryEquipment` reads. */
    private val countryFile =
        """{"indexes":{"unitclass":{"7":[$sourceEqid]}},
            "parsehints":["name","uclass","movmethod","movpoints","cost","ammo","fuel","attr","attrEx","country","icon","grounddef","yearavailable","yearexpired"],
            "units":{"$sourceEqid":["Tabor",7,2,5,3,2,0,0,0,$fileNumber,"resources/units/images/kaiser/jcl45.png",1,1914,1950]}}"""

    @BeforeTest
    fun setup() {
        installTestWorld()
        installEnglishUiBundleForTests()
        LogisticsEquipment.installForTest(authored)
        Equipment.name = "eqp-test"
        Equipment.parseCountryEquipment(fileNumber, JSON.parse(countryFile))
        Equipment.putEquipment(
            depotRecordEqid,
            EquipmentData().apply {
                name = "Supply Depot"
                uclass = UnitClass.FORTIFICATION.value
                grounddef = 4
            },
        )
        ruleset()
    }

    @AfterTest
    fun teardown() {
        LogisticsEquipment.resetForTest()
        Equipment.name = ""
        clearTestWorld()
    }

    private fun city(
        map: GameMap,
        row: Int,
        col: Int,
        ownerId: Int = friendly.id,
    ) = map.map!![row][col].apply {
        terrain = TerrainType.CITY.value
        owner = ownerId
    }

    private fun column(
        map: GameMap,
        row: Int,
        col: Int,
    ): GameUnit =
        GameUnit(variantEqid).apply {
            id = 500 + row * 10 + col
            owner = friendly.id
            player = friendly
            map.map!![row][col].setUnit(this)
            map.addUnit(this)
        }

    @Test
    fun theVariantIsTheSourcePlusTheSupplyUnitSpecial() {
        val source = Equipment.getEquipment(sourceEqid)!!
        val variant = Equipment.getEquipment(variantEqid)
        assertNotNull(variant, "built while its source's country file was parsed")
        assertEquals(source.icon, variant.icon, "the source's assets")
        assertEquals(source.movpoints, variant.movpoints)
        assertEquals(source.grounddef, variant.grounddef, "as vulnerable as the wagon")
        assertEquals(8, variant.cost)
        assertEquals(0, variant.ammo, "no weapon ammunition to reinterpret as stock")
        assertTrue(variant.attrEx and ATTR_EX_MASK_SUPPLY_UNIT != 0, "the real capability")
        assertTrue(variant.attr and ATTR_MASK_NO_AI_BUY != 0, "AI logistics is deferred")
        assertEquals(0, source.attrEx and ATTR_EX_MASK_SUPPLY_UNIT, "the imported transport is unchanged")
        assertEquals("Supply Tabor", variant.name)
        assertNull(LogisticsEquipment.description(sourceEqid), "the imported wagon keeps its own prose")
        // The shipped roster's text, en: every authored id has a name and a description.
        val shipped =
            org.osada.i18n.I18n
                .tOrNull("equipment.osada_logistics.900001.description")
        assertTrue(shipped?.contains("route to a working friendly city") == true, "$shipped")
    }

    @Test
    fun itIsBoughtAsAFormationAndNeverAttachedAsATransport() {
        assertTrue(Equipment.isPurchasableGroundTransport(variantEqid), "a supply column is a formation")
        assertFalse(Equipment.isPurchasableGroundTransport(sourceEqid), "a plain wagon stays attach-only")
        assertFalse(LogisticsEquipment.isOrganicTransportChoice(variantEqid))
        assertTrue(LogisticsEquipment.isOrganicTransportChoice(sourceEqid))
        assertFalse(Equipment.isAiPurchasable(variantEqid))
    }

    @Test
    fun itIsOfferedOnlyUnderThePolicyAndForItsEfile() {
        assertEquals(listOf(variantEqid), Equipment.applyAvailabilityFilter(listOf(variantEqid)))
        ruleset(RuleKey.LOGISTICS_POLICY to 0)
        assertEquals(emptyList(), Equipment.applyAvailabilityFilter(listOf(variantEqid)), "Author's Vision terms")
        ruleset()
        Equipment.name = "eqp-other"
        assertEquals(emptyList(), Equipment.applyAvailabilityFilter(listOf(variantEqid)), "another efile")
    }

    /** The authored column helps a real recipient: rules, action, refill, explanation; then loses
     *  and regains its connection. */
    @Test
    fun aNewSupplyColumnHelpsARealRecipientOnlyWhileConnected() {
        // Version 2's connected-only depot; version 3's reserves are `LogisticsReservesTest`'s.
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT)
        val map = world().also { GameHolder.instance = holderFor(it) }
        val source = city(map, 0, 3)
        val tabor = column(map, 2, 3)
        val recipient =
            place(map, riflemanEqid, 2, 4, 0).apply {
                ammo = 0
                hasMoved = true
            }
        assertTrue(DepotSupply.isDepot(tabor), "the tag reaches the depot rule")
        assertNotNull(DepotSupply.supplierFor(map, recipient))
        assertTrue(
            UnitActionAvailability
                .forAction(
                    UnitActionId.RESUPPLY,
                    UnitActionContext(map, recipient, friendly),
                ).enabled,
        )
        val context = SupplyContextRules.getSupplyContext(map, recipient)
        assertEquals(SupplySource.DEPOT, context.source)
        val gain = SupplyRules.getResupplyValue(map, recipient).ammo
        assertEquals(SupplyGain.mainGain(8, context.efficiencyPercent / 100.0), gain, "applied = explained")
        assertTrue(gain >= 6, "8 ammunition at the route's share, no field ceiling: +$gain")
        val text = UnitActionPresenter.supplyFactorLines(context).joinToString(" ") { it.text }
        assertTrue(text.contains("connected depot"), text)

        source.owner = hostile.id
        assertNull(DepotSupply.supplierFor(map, recipient), "cut off: no help")
        assertFalse(SupplyRules.canResupply(map, recipient), "and the moved recipient waits")
        assertTrue(SupplyContextRules.getSupplyContext(map, recipient).depotCutOff)

        source.owner = friendly.id
        assertNotNull(DepotSupply.supplierFor(map, recipient), "reconnected")
    }

    /** Depots are distribution points, not sources: a chain of them reaches no further. */
    @Test
    fun aChainOfDepotsCreatesNoSourceAndNoReach() {
        val map = world().also { GameHolder.instance = holderFor(it) }
        city(map, 0, 0)
        val near = column(map, 1, 0)
        val far = column(map, 7, 7)
        val linked = column(map, 6, 7)
        assertTrue(LogisticsPolicy.depotConnected(map, near))
        assertFalse(LogisticsPolicy.depotConnected(map, far), "too far from any source")
        assertFalse(LogisticsPolicy.depotConnected(map, linked), "beside another depot is not beside a source")
        assertFalse(RegionalSupply.isSource(map, map.map!![1][0], 0), "a depot's hex is no source")
    }

    /** The imported dedicated supply records act as depots under the policy only, connected-only. */
    @Test
    fun aStaticSupplyDepotRecordFollowsTheConnectedOnlyRule() {
        // Version 2's connected-only depot; version 3's reserves are `LogisticsReservesTest`'s.
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.INTERDICTION_GRADIENT)
        val map = world().also { GameHolder.instance = holderFor(it) }
        city(map, 0, 3)
        val depot = place(map, depotRecordEqid, 2, 3, 0)
        val recipient = place(map, riflemanEqid, 2, 4, 0).apply { ammo = 0 }
        assertTrue(DepotSupply.isDepot(depot))
        assertNotNull(DepotSupply.supplierFor(map, recipient))
        map.map!![0][3].owner = hostile.id
        assertNull(DepotSupply.supplierFor(map, recipient), "a fortification name is no independent source")
        map.map!![0][3].owner = friendly.id
        ruleset(RuleKey.LOGISTICS_POLICY to 0)
        assertFalse(DepotSupply.isDepot(depot), "Author's Vision: the imported record is unchanged")
    }

    /** A save holding a variant resolves the country file its source lives in. */
    @Test
    fun aSavedVariantLoadsItsSourcesFile() {
        EquipmentCountryIndex.installForTest(listOf(listOf(fileNumber, sourceEqid, sourceEqid)))
        assertEquals(setOf(fileNumber), EquipmentCountryIndex.countryFilesFor(listOf(variantEqid)))
        EquipmentCountryIndex.resetForTest()
    }
}
