package org.osada.rules

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.TerrainType
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.addPlayer
import org.osada.model.addUnit
import org.osada.model.allocMap
import org.osada.rules.ruleset.LogisticsPolicyVersions
import org.osada.rules.ruleset.RuleKey
import org.osada.rules.ruleset.RulesetDefaults
import org.osada.rules.ruleset.RulesetResolver
import org.osada.rules.ruleset.RulesetSource
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The logistics policy's version 2: enemy interdiction fades over three hexes of the regional route
 * (`SupplyInterdiction.enemySurcharge`, owner 2026-10-21). Trial values 4 / 2 / 1, cap 8.
 */
class InterdictionGradientTest : OgRulesTestHarness() {
    private val noZocEqid = 950
    private val fighterEqid = 951
    private var fogWasOff = false

    @BeforeTest
    fun setup() {
        installTestWorld()
        Equipment.putEquipment(
            noZocEqid,
            EquipmentData().apply {
                name = "Supply Column"
                uclass = UnitClass.GROUND_TRANSPORT.value
                movmethod = MovMethod.WHEELED.value
                movpoints = 6
                attr2 = 64
            },
        )
        Equipment.putEquipment(
            fighterEqid,
            EquipmentData().apply {
                name = "Fighter"
                uclass = UnitClass.FIGHTER.value
                target = UnitType.AIR.value
                movmethod = MovMethod.AIR.value
                movpoints = 10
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

    /** A 13x13 clear map, so three rings fit around the centre. */
    private fun bigMap(): GameMap =
        GameMap()
            .apply {
                rows = 13
                cols = 13
                allocMap()
                addPlayer(friendly)
                addPlayer(hostile)
                currentPlayer = friendly
                for (r in 0 until rows) for (c in 0 until cols) map!![r][c].terrain = TerrainType.CLEAR.value
            }.also { GameHolder.instance = holderFor(it) }

    /** The cost of walking [path] (its first cell is where the formation stands), as the search prices it. */
    private fun price(
        map: GameMap,
        path: List<Pair<Int, Int>>,
    ): Int {
        val interdiction = SupplyInterdiction.forSide(map, 0)
        return path.zipWithNext().sumOf { (a, b) ->
            RegionalSupply.entryCost(map, a.first, a.second, b.first, b.second, interdiction)!!
        }
    }

    private fun seeAll(map: GameMap) = map.map!!.forEach { row -> row.forEach { it.setSpotted(0, true) } }

    private fun surcharge(map: GameMap): IntArray =
        SupplyInterdiction.enemySurcharge(map, SupplyInterdiction.knownEnemyCells(map, 0))

    private fun at(
        map: GameMap,
        field: IntArray,
        row: Int,
        col: Int,
    ) = field[row * map.cols + col]

    /** A cell at exactly [d] hexes from ([row], [col]). */
    private fun cellAt(
        map: GameMap,
        row: Int,
        col: Int,
        d: Int,
    ): Pair<Int, Int> {
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                if (HexGeometry.distance(row, col, r, c) ==
                    d
                ) {
                    return r to c
                }
            }
        }
        error("no cell at $d")
    }

    @Test
    fun osadaDefaultRunsTheLatestVersionAndOlderBlocksKeepTheirVersion() {
        assertEquals(
            LogisticsPolicyVersions.AIRFIELD_SOURCES,
            RulesetDefaults.OSADA.getValue(RuleKey.LOGISTICS_POLICY),
        )
        val without = RulesetDefaults.OSADA - RuleKey.LOGISTICS_POLICY
        listOf(
            24 to 0,
            25 to LogisticsPolicyVersions.TRIAL_ONE,
            26 to LogisticsPolicyVersions.INTERDICTION_GRADIENT,
            27 to LogisticsPolicyVersions.FINITE_RESERVES,
            28 to LogisticsPolicyVersions.AIRFIELD_SOURCES,
        ).forEach { (schema, expected) ->
            val resolved = RulesetResolver.fromEffective("s", "S", RulesetSource.OSADA_DEFAULT, schema, without)
            assertEquals(expected, resolved.effective(RuleKey.LOGISTICS_POLICY), "schema $schema")
        }
        assertEquals(
            0,
            RulesetResolver.authorsVisionRule(RuleKey.LOGISTICS_POLICY).effective,
            "Author's Vision unchanged",
        )
    }

    @Test
    fun eachDistanceHasItsOwnSurcharge() {
        val map = bigMap()
        place(map, infantryEqid, 6, 6, 1)
        seeAll(map)
        val field = surcharge(map)
        assertEquals(0, at(map, field, 6, 6), "the enemy's own hex is closed, not surcharged")
        listOf(1 to 4, 2 to 2, 3 to 1, 4 to 0, 5 to 0).forEach { (d, expected) ->
            val (r, c) = cellAt(map, 6, 6, d)
            assertEquals(expected, at(map, field, r, c), "distance $d")
        }
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                val d = HexGeometry.distance(6, 6, r, c)
                assertEquals(
                    if (d in
                        1..3
                    ) {
                        SupplyInterdiction.GRADIENT[d]
                    } else {
                        0
                    },
                    at(map, field, r, c),
                    "hex $r,$c at $d",
                )
            }
        }
    }

    @Test
    fun overlappingAurasSumAndAreCapped() {
        val map = bigMap()
        place(map, infantryEqid, 6, 4, 1)
        place(map, infantryEqid, 6, 8, 1)
        seeAll(map)
        // (6,6) is two hexes from each: 2 + 2.
        assertEquals(4, at(map, surcharge(map), 6, 6))
        place(map, infantryEqid, 5, 6, 1)
        // Now also beside a third: 2 + 2 + 4 = 8, exactly the cap.
        assertEquals(SupplyInterdiction.GRADIENT_CAP, at(map, surcharge(map), 6, 6))
        place(map, infantryEqid, 7, 6, 1)
        assertEquals(SupplyInterdiction.GRADIENT_CAP, at(map, surcharge(map), 6, 6), "12 is capped at 8")
    }

    @Test
    fun hiddenNoZocAirAndDestroyedEnemiesDoNotInterdict() {
        val map = bigMap()
        val hidden = place(map, infantryEqid, 6, 6, 1)
        assertTrue(surcharge(map).all { it == 0 }, "an enemy nobody has seen")
        map.map!![6][6].delUnit(hidden)
        map.units.remove(hidden)

        place(map, noZocEqid, 6, 6, 1)
        val fighter =
            GameUnit(fighterEqid).apply {
                id = 1999
                owner = hostile.id
                player = hostile
            }
        map.map!![3][3].setUnit(fighter)
        map.addUnit(fighter)
        place(map, infantryEqid, 9, 9, 1).destroyed = true
        seeAll(map)
        assertTrue(surcharge(map).all { it == 0 }, "no-ZOC, air and destroyed formations add nothing")
    }

    @Test
    fun versionOneKeepsTheAdjacentOnlyAura() {
        ruleset(RuleKey.LOGISTICS_POLICY to LogisticsPolicyVersions.TRIAL_ONE)
        val map = bigMap()
        place(map, infantryEqid, 6, 4, 1)
        place(map, infantryEqid, 6, 8, 1)
        place(map, infantryEqid, 5, 6, 1)
        place(map, infantryEqid, 7, 6, 1)
        seeAll(map)
        val field = surcharge(map)
        assertEquals(8, at(map, field, 6, 6), "beside two of them, uncapped 4 each")
        val (r, c) = cellAt(map, 6, 4, 2)
        assertEquals(0, at(map, field, 0, 0), "nothing at distance 2 or 3 under version 1 ($r,$c)")
    }

    /**
     * Two parallel roads, rows 6 and 8, joined at both ends. An enemy two hexes off the northern
     * road surcharges it; the southern road keeps four hexes away. The search must take the
     * southern detour or something cheaper still, never the interdicted road's price.
     */
    @Test
    fun routefindingChoosesTheCheaperDetour() {
        val map = bigMap()
        val northern = (1..11).map { 6 to it }
        val southern = listOf(6 to 1, 7 to 1) + (1..11).map { 8 to it } + listOf(7 to 11, 6 to 11)
        layRoad(map, northern)
        layRoad(map, southern)
        map.map!![6][11].apply {
            terrain = TerrainType.CITY.value
            owner = friendly.id
        }
        val unit = place(map, sapperEqid, 6, 1, 0)
        val clear = RegionalSupply.routeCost(map, unit)!!

        place(map, infantryEqid, 4, 6, 1)
        seeAll(map)
        val north = price(map, northern)
        val south = price(map, southern)
        assertTrue(north > clear, "the northern road is interdicted: $north vs $clear")
        assertTrue(south < north, "the southern road is the cheaper way round: $south vs $north")
        val routed = RegionalSupply.routeCost(map, unit)!!
        assertTrue(
            routed in clear..south,
            "the search is never dearer than the detour: $routed, clear $clear, south $south",
        )
        assertTrue(routed < north, "and never pays the interdicted road's price: $routed vs $north")
    }

    /** The Supply map view and the unit card price every hex alike under version 2. */
    @Test
    fun theMapViewAndTheUnitResupplyAgree() {
        val map = bigMap()
        map.map!![2][10].apply {
            terrain = TerrainType.CITY.value
            owner = friendly.id
        }
        map.map!![10][2].apply {
            terrain = TerrainType.CITY.value
            owner = friendly.id
        }
        (0 until map.cols).forEach { map.map!![4][it].road = 1 }
        place(map, infantryEqid, 6, 6, 1)
        place(map, infantryEqid, 5, 9, 1)
        seeAll(map)
        val field = RegionalSupply.costField(map, 0)
        val view = HexSupply.View(map, 0)
        for (r in 0 until map.rows) {
            for (c in 0 until map.cols) {
                val hex = map.map!![r][c]
                if (hex.unit != null) continue
                val probe = place(map, sapperEqid, r, c, 0).apply { ammo = 0 }
                assertEquals(
                    RegionalSupply.routeCost(map, probe) ?: RegionalSupply.NO_ROUTE,
                    field[r * map.cols + c],
                    "route $r,$c",
                )
                val card = SupplyContextRules.getSupplyContext(map, probe).efficiencyPercent
                val reading = HexSupply.read(view, r, c)
                if (reading.status == HexSupply.Status.SUPPLIED) assertEquals(card, reading.percent, "share $r,$c")
                hex.delUnit(probe)
                map.units.remove(probe)
            }
        }
    }
}
