package org.osada.ui

import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.Cell
import org.osada.model.GameMap
import org.osada.model.TerrainEx
import org.osada.rules.HexSupply
import org.osada.rules.OgRulesTestHarness
import org.osada.rules.RegionalSupply
import org.osada.rules.SupplyContextRules
import org.osada.rules.ruleset.RuleKey
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Supply toggle's map shading (`ui/SupplyAreaOverlay`, `rules/HexSupply`). */
class SupplyAreaOverlayTest : OgRulesTestHarness() {
    private var fogWasOff = false
    private var supplyWas = false
    private val unshaded = SupplyAreaOverlay.UNSHADED

    @BeforeTest
    fun setup() {
        installTestWorld()
        installEnglishUiBundleForTests()
        fogWasOff = uiSettings.noFOW
        supplyWas = uiSettings.supplyArea
        uiSettings.noFOW = false
        uiSettings.supplyArea = true
        ruleset(RuleKey.REGIONAL_SUPPLY to 1)
    }

    @AfterTest
    fun teardown() {
        uiSettings.noFOW = fogWasOff
        uiSettings.supplyArea = supplyWas
        SupplyAreaOverlay.inspect(null)
        byId("osadaSupplyLegend")?.let { delTag(it) }
        clearTestWorld()
    }

    private fun cityAt(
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

    private fun seeEverything(map: GameMap) = map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }

    private fun cell(
        map: GameMap,
        row: Int,
        col: Int,
    ) = row * map.cols + col

    private fun field(map: GameMap): IntArray = SupplyAreaOverlay.compute(HexSupply.View(map, 0))

    @Test
    fun theShadingIsWhatTheSupplyActionWouldApply() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        map.map!![2][3].terrain = TerrainType.FOREST.value
        seeEverything(map)
        val percents = field(map)
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                val probe = place(map, sapperEqid, r, c, 0)
                val expected = SupplyContextRules.getSupplyContext(map, probe).efficiencyPercent
                assertEquals(expected, percents[cell(map, r, c)], "hex $r,$c")
                map.map!![r][c].delUnit(probe)
                map.units.remove(probe)
            }
        }
        assertEquals(100, percents[cell(map, 0, 0)])
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, percents[cell(map, 7, 7)], "far corner: the route caps it")
    }

    @Test
    fun underTheStandardRulesTheGroundDecidesNotTheDistance() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        TerrainEx.setForTest(
            emptyMap(),
            supplyFactorMap = mapOf(TerrainType.CLEAR.value to 80, TerrainType.FOREST.value to 50),
        )
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        map.map!![5][5].terrain = TerrainType.FOREST.value
        seeEverything(map)
        val percents = field(map)
        assertEquals(100, percents[cell(map, 0, 0)])
        assertEquals(80, percents[cell(map, 0, 1)])
        assertEquals(80, percents[cell(map, 7, 7)], "as far from the city, as well supplied")
        assertEquals(50, percents[cell(map, 5, 5)])
    }

    @Test
    fun theFogAndItsEdgeAreLeftUnshaded() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        val map = world()
        GameHolder.instance = holderFor(map)
        for (r in 0..3) for (c in 0 until map.cols) map.map!![r][c].setSpotted(0, true)
        val percents = field(map)
        assertTrue(percents[cell(map, 1, 3)] != unshaded, "in sight, away from the fog")
        assertEquals(unshaded, percents[cell(map, 3, 3)], "in sight, but beside the fog")
        assertEquals(unshaded, percents[cell(map, 5, 3)], "in the fog")
    }

    @Test
    fun seenEnemiesCountHiddenOnesCannotShowThrough() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        val map = world()
        GameHolder.instance = holderFor(map)
        map.map!![0][0].terrain = TerrainType.OCEAN.value
        for (r in 0..4) for (c in 0 until map.cols) map.map!![r][c].setSpotted(0, true)
        val clear = field(map)
        assertEquals(unshaded, clear[cell(map, 0, 0)], "nothing stands on the sea")

        // In the fog: its neighbours are all fog or fog's edge already, so nothing changes.
        place(map, infantryEqid, 6, 4, 1)
        assertTrue(clear.contentEquals(field(map)), "an unseen raider must not show through the shading")

        place(map, infantryEqid, 2, 4, 1)
        val seen = field(map)
        assertEquals(unshaded, seen[cell(map, 2, 4)], "the seen raider's own hex")
        assertTrue(seen[cell(map, 2, 3)] < clear[cell(map, 2, 3)], "beside a seen raider the refill drops")
    }

    @Test
    fun aFriendlyDepotAlongsideRestoresTheFullRefill() {
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        val map = world()
        GameHolder.instance = holderFor(map)
        seeEverything(map)
        place(map, truckEqid, 3, 3, 0).isScenarioDepot = true
        val percents = field(map)
        assertEquals(100, percents[cell(map, 3, 4)])
        assertTrue(percents[cell(map, 6, 6)] < 100)
    }

    @Test
    fun theFieldIsOffWithTheToggle() {
        val map = world()
        GameHolder.instance = holderFor(map)
        assertNotNull(SupplyAreaOverlay.current(map, 0))
        uiSettings.supplyArea = false
        assertNull(SupplyAreaOverlay.current(map, 0))
    }

    @Test
    fun theFieldKeepsItsRevisionUntilAHexChanges() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        seeEverything(map)
        val first = SupplyAreaOverlay.current(map, 0)!!
        assertSame(first, SupplyAreaOverlay.current(map, 0), "nothing changed")

        // A capture changes the route under regional supply.
        map.map!![0][0].owner = hostile.id
        val captured = SupplyAreaOverlay.current(map, 0)!!
        assertTrue(captured.revision > first.revision)
        assertEquals(RegionalSupply.EMERGENCY_PERCENT, captured.percents[cell(map, 0, 1)])

        // Switching the rule off reshades by the ground alone.
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        val standard = SupplyAreaOverlay.current(map, 0)!!
        assertTrue(standard.revision > captured.revision)
        assertEquals(false, standard.regional)
    }

    @Test
    fun theLegendExplainsTheClickedHex() {
        val map = world()
        GameHolder.instance = holderFor(map).apply { spotSide = 0 }
        cityAt(map, 0, 0)
        map.map!![0][1].terrain = TerrainType.FOREST.value
        for (r in 0..3) for (c in 0 until map.cols) map.map!![r][c].setSpotted(0, true)
        SupplyAreaLegend.sync(map)
        val legend = byId("osadaSupplyLegend")
        assertNotNull(legend)
        assertEquals(false, legend.hidden)
        val detail = { legend.querySelector(".osada-supply-legend__detail")?.textContent.orEmpty() }
        assertTrue(detail().contains("Click a hex"), detail())

        SupplyAreaOverlay.inspect(Cell(0, 1))
        SupplyAreaLegend.sync(map)
        assertTrue(detail().contains("% of supply"), detail())
        assertTrue(!detail().contains("Effective supply"), "the heading already states the number: ${detail()}")
        assertTrue(detail().contains("Supply route"), detail())

        SupplyAreaOverlay.inspect(Cell(6, 6))
        SupplyAreaLegend.sync(map)
        assertTrue(detail().contains("fog of war"), detail())

        uiSettings.supplyArea = false
        SupplyAreaLegend.sync(map)
        assertEquals(true, legend.hidden)
    }

    @Test
    fun theToggleIsAPersistedViewSetting() {
        uiSettings.supplyArea = true
        assertEquals(true, JSON.parse<dynamic>(JSON.stringify(uiSettings)).supplyArea)
    }
}
