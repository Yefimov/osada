package org.osada.rules.ruleset

import org.osada.Game
import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.model.EfileConfig
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.resetEquipment
import org.osada.rules.AttackEligibility
import org.osada.rules.WeatherCombatRules
import org.osada.scenario.Scenario
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The former "aircraft in bad weather" overlay (`tools/og-import/OG_REGISTER.md` §2.3). It left the built-in list on
 * 2026-10-22 because OSADA Default flies aircraft in bad weather; a battle saved under it must still read back with
 * its source and its rules.
 */
class AviationTrialProfileTest {
    private val fighterEqid = 7301

    @BeforeTest
    fun setup() {
        EfileConfig.resetForTest()
        ActiveRuleset.resetForTest()
        GameHolder.instance = Game().apply { scenario = Scenario(null).apply { atmosferic = SNOW } }
        Equipment.resetEquipment()
        Equipment.putEquipment(
            fighterEqid,
            EquipmentData().apply {
                uclass = UnitClass.FIGHTER.value
                target = UnitType.AIR.value
                movmethod = MovMethod.AIR.value
                ammo = 8
            },
        )
    }

    @AfterTest
    fun tearDown() {
        ActiveRuleset.resetForTest()
        GameHolder.instance = null
    }

    private fun select(source: RulesetSource) {
        ActiveRuleset.set(RulesetResolver.resolve(RulesetProfileStore.builtIns().first { it.source == source }))
    }

    /** What a save written before 2026-10-22 under the overlay carries. */
    private fun savedUnderTheOverlay(): ResolvedRuleset =
        RulesetResolver.resolve(
            RulesetProfile(
                id = RulesetProfile.AVIATION_TRIAL_ID,
                name = "",
                source = RulesetSource.AVIATION_TRIAL,
                overrides = mapOf(RuleKey.WEATHER_GROUNDS_AIRCRAFT to 0),
            ),
        )

    private fun fighter() =
        GameUnit(fighterEqid).apply {
            owner = 0
            player = Player().apply { id = 0 }
        }

    @Test
    fun theOverlayIsNoLongerABuiltIn() {
        assertTrue(RulesetProfileStore.builtIns().none { it.source == RulesetSource.AVIATION_TRIAL })
        assertNull(RulesetProfileStore.byId(RulesetProfile.AVIATION_TRIAL_ID))
    }

    @Test
    fun aBattleSavedUnderTheOverlayKeepsItsSourceAndFliesInSnow() {
        val restored = deserializeRuleset(serializeRuleset(savedUnderTheOverlay()))!!
        assertEquals(RulesetSource.AVIATION_TRIAL, restored.source)
        assertEquals(RulesetProfile.AVIATION_TRIAL_ID, restored.id)
        ActiveRuleset.set(restored)
        assertFalse(AttackEligibility.airGroundedByWeather(fighter()))
        assertTrue(ActiveRuleset.flag(RuleKey.WEATHER_HALVES_AIR_GROUND, false), "halved air-ground fire stays")
        assertEquals(3, WeatherCombatRules.defenseBonus(), "the rain/snow defence bonus stays")
    }

    @Test
    fun osadaDefaultFliesAircraftInSnow() {
        select(RulesetSource.OSADA_DEFAULT)
        assertFalse(AttackEligibility.airGroundedByWeather(fighter()))
    }

    @Test
    fun authorsVisionStillGroundsAircraftInSnow() {
        select(RulesetSource.AUTHORS_VISION)
        assertTrue(AttackEligibility.airGroundedByWeather(fighter()))
    }

    private companion object {
        const val SNOW = 3
    }
}
