package org.osada.ui

import org.osada.GameHolder
import org.osada.TerrainType
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.GameMap
import org.osada.rules.OgRulesTestHarness
import org.osada.rules.RegionalSupply
import org.osada.rules.ruleset.RuleKey
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The Supply toggle's map shading (`ui/SupplyAreaOverlay`, `docs/design/regional-supply.md` §5). */
class SupplyAreaOverlayTest : OgRulesTestHarness() {
    private var fogWasOff = false
    private var supplyWas = false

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

    @Test
    fun bandsFollowTheRuleShares() {
        assertEquals(SupplyAreaOverlay.Band.FULL, SupplyAreaOverlay.band(100))
        assertEquals(SupplyAreaOverlay.Band.REDUCED, SupplyAreaOverlay.band(SupplyAreaOverlay.REDUCED_FLOOR))
        assertEquals(SupplyAreaOverlay.Band.LOW, SupplyAreaOverlay.band(SupplyAreaOverlay.REDUCED_FLOOR - 1))
        assertEquals(SupplyAreaOverlay.Band.LOW, SupplyAreaOverlay.band(RegionalSupply.EMERGENCY_PERCENT + 1))
        assertEquals(SupplyAreaOverlay.Band.CUT, SupplyAreaOverlay.band(RegionalSupply.EMERGENCY_PERCENT))
    }

    @Test
    fun theShadingIsTheShareAFormationThereWouldGet() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        val bands = SupplyAreaOverlay.compute(map, 0)
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                val probe = place(map, sapperEqid, r, c, 0)
                val expected = SupplyAreaOverlay.band(RegionalSupply.access(map, probe).percent)
                assertEquals(expected, bands[cell(map, r, c)], "hex $r,$c")
                map.map!![r][c].delUnit(probe)
                map.units.remove(probe)
            }
        }
        assertEquals(SupplyAreaOverlay.Band.FULL, bands[cell(map, 0, 0)])
        assertEquals(SupplyAreaOverlay.Band.CUT, bands[cell(map, 7, 7)], "far corner of an 8x8 map")
    }

    @Test
    fun waterAndKnownEnemiesAreLeftUnshadedHiddenEnemiesChangeNothing() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 4, 7)
        map.map!![0][0].terrain = TerrainType.OCEAN.value
        val clear = SupplyAreaOverlay.compute(map, 0)
        assertNull(clear[cell(map, 0, 0)], "nothing stands on the sea")

        place(map, infantryEqid, 4, 5, 1)
        val hidden = SupplyAreaOverlay.compute(map, 0)
        assertTrue(clear.contentEquals(hidden), "an unseen raider must not show through the shading")

        seeEverything(map)
        val seen = SupplyAreaOverlay.compute(map, 0)
        assertNull(seen[cell(map, 4, 5)], "the known raider's own hex")
        assertNotEquals(clear.toList(), seen.toList(), "a known raider forces detours")
    }

    @Test
    fun theFieldIsOffWithTheToggleOrTheRule() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        assertNotNull(SupplyAreaOverlay.current(map, 0))
        uiSettings.supplyArea = false
        assertNull(SupplyAreaOverlay.current(map, 0))
        uiSettings.supplyArea = true
        ruleset(RuleKey.REGIONAL_SUPPLY to 0)
        assertNull(SupplyAreaOverlay.current(map, 0), "no regional share without the rule")
    }

    @Test
    fun theCacheHoldsUntilAnInputChanges() {
        val map = world()
        GameHolder.instance = holderFor(map)
        cityAt(map, 0, 0)
        val first = SupplyAreaOverlay.current(map, 0)!!
        assertSame(first, SupplyAreaOverlay.current(map, 0), "nothing changed")

        // A friendly formation arriving changes nothing the route reads.
        place(map, sapperEqid, 3, 3, 0)
        assertSame(first, SupplyAreaOverlay.current(map, 0))

        // A capture does.
        map.map!![0][0].owner = hostile.id
        val captured = SupplyAreaOverlay.current(map, 0)!!
        assertTrue(captured.revision > first.revision)
        assertEquals(SupplyAreaOverlay.Band.CUT, captured.bands[cell(map, 0, 1)])

        // So does a sighting: an enemy becoming known, not merely present.
        map.map!![0][0].owner = friendly.id
        val retaken = SupplyAreaOverlay.current(map, 0)!!
        place(map, infantryEqid, 0, 2, 1)
        assertSame(retaken, SupplyAreaOverlay.current(map, 0), "unseen")
        seeEverything(map)
        assertTrue(SupplyAreaOverlay.current(map, 0)!!.revision > retaken.revision, "seen")

        // And the viewing side.
        val seen = SupplyAreaOverlay.current(map, 0)!!
        assertTrue(SupplyAreaOverlay.current(map, 1)!!.revision > seen.revision)
    }

    @Test
    fun theLegendQuotesTheRouteAndTheActualRefillForASelectedFormation() {
        val map = world()
        GameHolder.instance = holderFor(map).apply { spotSide = 0 }
        cityAt(map, 0, 0)
        // Forest lowers the local factor; the city is next door, so the route lets all through.
        map.map!![0][1].terrain = TerrainType.FOREST.value
        val unit = place(map, sapperEqid, 0, 1, 0)
        map.currentUnit = unit
        SupplyAreaLegend.sync(map)
        val legend = byId("osadaSupplyLegend")
        assertNotNull(legend)
        assertEquals(false, legend.hidden)
        val text = legend.querySelector(".osada-supply-legend__unit")?.textContent.orEmpty()
        assertTrue(text.contains("route 100%"), text)
        assertTrue(text.contains("refill here"), text)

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
