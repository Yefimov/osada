package org.osada.rules.ruleset

import org.osada.model.EfileConfig
import org.osada.uiSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Author's Vision, after it was made to mean what its name says.
 *
 * This class replaces `OgFidelityProfileTest`, which asserted a third built-in profile that no
 * longer exists. The reason it no longer exists is the thing under test here: **Author's Vision
 * now defers to each scenario's own authored switches**, so it already runs what Open General runs
 * and a bundled "Open General Fidelity" preset had nothing left to add.
 *
 * Two failures would matter most, and both are one line away:
 *
 *  * **overriding the author.** Resolving a scenario-authored rule to OSADA's off is exactly the
 *    bug §AC fixed: it silently discarded the option bits §O imported into 397 scenario XMLs.
 *  * **flattening a content value the profile has no opinion about.** LXF ships `flak_range = 4`;
 *    narrowing it would rewrite that campaign's air war, which is what
 *    `docs/design/ruleset-profiles.md` §2 exists to prevent.
 */
class AuthorsVisionProfileTest {
    private val stalinBefore = uiSettings.stalinRegime

    @BeforeTest
    fun setup() {
        EfileConfig.resetForTest()
        ActiveRuleset.resetForTest()
        uiSettings.stalinRegime = false
    }

    @AfterTest
    fun tearDown() {
        EfileConfig.resetForTest()
        ActiveRuleset.resetForTest()
        uiSettings.stalinRegime = stalinBefore
    }

    private fun authorsVision(): ResolvedRuleset =
        RulesetResolver.resolve(
            RulesetProfileStore.builtIns().first { it.source == RulesetSource.AUTHORS_VISION },
        )

    private fun osadaDefault(): ResolvedRuleset =
        RulesetResolver.resolve(
            RulesetProfileStore.builtIns().first { it.source == RulesetSource.OSADA_DEFAULT },
        )

    /** The rules whose master switch Author's Vision hands to the scenario. */
    private val scenarioAuthored =
        listOf(
            RuleKey.EXTENDED_LOS,
            RuleKey.AIR_ZOC,
            RuleKey.EXTENDED_NAVAL,
            RuleKey.BARRAGE,
            RuleKey.BUILD_AND_REPAIR,
            // Joined 2026-09-24: its gate is the campaign record's `autorefit`, from `.xcam` @540.
            RuleKey.CAMPAIGN_AUTO_REFIT,
        )

    @Test
    fun theBuiltInProfilesAreTheTwoBaselinesThenTheOptInTrial() {
        val builtIns = RulesetProfileStore.builtIns()

        // The OG preset was retired; the aviation trial (2026-09-27) is an opt-in overlay listed
        // last, never a default.
        assertEquals(
            listOf(RulesetSource.AUTHORS_VISION, RulesetSource.OSADA_DEFAULT, RulesetSource.AVIATION_TRIAL),
            builtIns.map { it.source },
        )
    }

    /** Schema 24: OSADA Default runs barrage and craters; Author's Vision hands barrage to the
     *  scenario and keeps OSADA's crater invention off. */
    @Test
    fun cratersAreOnInOsadaDefaultAndOffInAuthorsVision() {
        assertEquals(1, osadaDefault().effective(RuleKey.BARRAGE))
        assertEquals(1, osadaDefault().effective(RuleKey.CRATERS))
        assertEquals(0, authorsVision().effective(RuleKey.CRATERS))
        assertEquals(RuleProvenance.NOT_OPEN_GENERAL, authorsVision().rule(RuleKey.CRATERS).provenance)
    }

    /** 2026-10-16 (owner): OSADA Default's supply radiates from the side's own cities, ports and
     *  stations; Author's Vision keeps OSADA's route rule off, as Open General has none. */
    @Test
    fun regionalSupplyIsOnInOsadaDefaultAndOffInAuthorsVision() {
        assertEquals(1, osadaDefault().effective(RuleKey.REGIONAL_SUPPLY))
        assertEquals(0, authorsVision().effective(RuleKey.REGIONAL_SUPPLY))
        assertEquals(RuleProvenance.NOT_OPEN_GENERAL, authorsVision().rule(RuleKey.REGIONAL_SUPPLY).provenance)
    }

    /** 2026-10-16 (owner): OSADA Default flies aircraft in bad weather, fire halved; Author's
     *  Vision keeps Open General's grounding. */
    @Test
    fun osadaDefaultFliesInBadWeatherAuthorsVisionGrounds() {
        assertEquals(0, osadaDefault().effective(RuleKey.WEATHER_GROUNDS_AIRCRAFT))
        assertEquals(1, osadaDefault().effective(RuleKey.WEATHER_HALVES_AIR_GROUND))
        assertEquals(1, authorsVision().effective(RuleKey.WEATHER_GROUNDS_AIRCRAFT))
        assertEquals(
            RuleProvenance.OPEN_GENERAL_RULE,
            authorsVision().rule(RuleKey.WEATHER_GROUNDS_AIRCRAFT).provenance,
        )
    }

    /** 2026-10-16 (owner): the supply-and-position set OSADA Default turned on. Author's Vision
     *  keeps its earlier values for the three OG rules and leaves OSADA's railway demolition off. */
    @Test
    fun osadaDefaultRunsTheLogisticsSetAuthorsVisionHolds() {
        val osada = osadaDefault()
        val authors = authorsVision()
        listOf(RuleKey.SNOW_FUEL, RuleKey.DRY_UNIT_PENALTIES, RuleKey.INSTALLATION_SPOTTING).forEach { rule ->
            assertEquals(1, osada.effective(rule), rule.key)
            assertEquals(0, authors.effective(rule), rule.key)
            assertEquals(RuleProvenance.EARLIER_BASELINE, authors.rule(rule).provenance, rule.key)
        }
        assertEquals(1, osada.effective(RuleKey.RAIL_DEMOLITION))
        assertEquals(1, osada.effective(RuleKey.BUILD_AND_REPAIR))
        assertEquals(0, authors.effective(RuleKey.RAIL_DEMOLITION))
        assertEquals(RuleProvenance.NOT_OPEN_GENERAL, authors.rule(RuleKey.RAIL_DEMOLITION).provenance)
    }

    /** 2026-10-16 (owner): OSADA Default lays minefields; Author's Vision keeps OG's optional rule off. */
    @Test
    fun minefieldsAreOnInOsadaDefaultAndOffInAuthorsVision() {
        assertEquals(1, osadaDefault().effective(RuleKey.MINEFIELDS))
        assertEquals(0, authorsVision().effective(RuleKey.MINEFIELDS))
        assertEquals(RuleProvenance.OPEN_GENERAL_RULE, authorsVision().rule(RuleKey.MINEFIELDS).provenance)
    }

    /** 2026-10-16 (owner): aircraft attacking in bad weather always fire through it at half. */
    @Test
    fun aircraftInBadWeatherAlwaysHalveTheirFire() {
        val aviation = RulesetResolver.resolve(RulesetProfileStore.byId(RulesetProfile.AVIATION_TRIAL_ID)!!)
        assertEquals(0, aviation.effective(RuleKey.WEATHER_GROUNDS_AIRCRAFT))
        assertEquals(1, aviation.effective(RuleKey.WEATHER_HALVES_AIR_GROUND))

        val asked =
            RulesetProfile(
                "custom-no-halving",
                "No halving",
                overrides = mapOf(RuleKey.WEATHER_GROUNDS_AIRCRAFT to 0, RuleKey.WEATHER_HALVES_AIR_GROUND to 0),
            )
        val pinned = RulesetResolver.resolve(asked).rule(RuleKey.WEATHER_HALVES_AIR_GROUND)
        assertEquals(1, pinned.effective, "flying in bad weather pins the halving on")
        assertEquals(0, pinned.requested, "what the profile asked is kept")

        val grounded =
            RulesetProfile(
                "custom-grounded",
                "Grounded",
                overrides =
                    mapOf(
                        RuleKey.WEATHER_HALVES_AIR_GROUND to 0,
                    ),
            )
        assertEquals(
            0,
            RulesetResolver.resolve(grounded).effective(RuleKey.WEATHER_HALVES_AIR_GROUND),
            "free otherwise",
        )
    }

    @Test
    fun aCustomProfileKeepsItsExplicitCraterChoice() {
        val on = RulesetResolver.resolve(RulesetProfile("custom-on", "On", overrides = mapOf(RuleKey.CRATERS to 1)))
        val silent = RulesetResolver.resolve(RulesetProfile("custom-silent", "Silent"))

        assertEquals(1, on.effective(RuleKey.CRATERS))
        assertEquals(0, silent.effective(RuleKey.CRATERS), "a silent custom profile follows Author's Vision")
    }

    @Test
    fun aStoredBlockKeepsTheValuesItResolved() {
        val stored =
            RulesetResolver.fromEffective(
                "osada-default",
                "OSADA Default",
                RulesetSource.OSADA_DEFAULT,
                23,
                mapOf(RuleKey.BARRAGE to 0, RuleKey.CRATERS to 0),
            )
        val older = RulesetResolver.fromEffective("x", "Old", RulesetSource.CUSTOM, 7, emptyMap())

        assertEquals(0, stored.effective(RuleKey.CRATERS))
        assertEquals(0, stored.effective(RuleKey.BARRAGE))
        assertEquals(0, older.effective(RuleKey.CRATERS), "a pre-24 block missing the key ran without it")
        assertEquals(0, older.effective(RuleKey.BARRAGE))
    }

    @Test
    fun authorsVisionHandsEveryScenarioAuthoredRuleToTheScenario() {
        val resolved = authorsVision()

        scenarioAuthored.forEach { rule ->
            assertEquals(1, resolved.effective(rule), "${rule.key} must not override the author")
            assertEquals(
                RuleProvenance.SCENARIO_AUTHORED,
                resolved.rule(rule).provenance,
                "${rule.key} should say the SCENARIO chose this, not OSADA",
            )
        }
    }

    @Test
    fun osadaDefaultStillOverridesTheAuthor() {
        val resolved = osadaDefault()

        // The whole point of the second profile: one documented baseline, identical for every
        // content. A player who picks it is asking NOT to follow the author.
        scenarioAuthored.forEach { rule ->
            val baseline = RulesetDefaults.OSADA.getValue(rule)
            assertEquals(baseline, resolved.effective(rule), "${rule.key} is OSADA's baseline here")
            assertEquals(RuleProvenance.OSADA_DEFAULT, resolved.rule(rule).provenance)
        }
        // Barrage is the one of them OSADA's baseline turns on (schema 24); the others stay off.
        assertEquals(1, resolved.effective(RuleKey.BARRAGE))
        assertEquals(0, resolved.effective(RuleKey.EXTENDED_LOS))
    }

    @Test
    fun rulesWithNoScenarioSwitchStayOnOsadasDefault() {
        val resolved = authorsVision()

        // Nothing in the content asks for these, so Author's Vision has nobody to defer to.
        // (Minefields left this list on 2026-10-16: OSADA Default lays them, Author's Vision keeps
        // them off by name -- `minefieldsAreOnInOsadaDefaultAndOffInAuthorsVision`.)
        listOf(
            RuleKey.COUNTERBATTERY,
            RuleKey.NAVAL_CRITICAL_HITS,
        ).forEach { rule ->
            assertEquals(0, resolved.effective(rule), "${rule.key} has no per-scenario switch")
            assertEquals(RuleProvenance.OSADA_DEFAULT, resolved.rule(rule).provenance)
        }
    }

    @Test
    fun aContentValueIsNeverNarrowedByTheProfile() {
        EfileConfig.setForTest(intKeyMap = mapOf("flak_range" to 4))

        val resolved = authorsVision()

        // §2: LXF's flak_range = 4 is the author's air war, not an out-of-range value to correct.
        assertEquals(4, resolved.effective(RuleKey.FLAK_RANGE))
        assertEquals(RuleProvenance.EFILE_EXPLICIT, resolved.rule(RuleKey.FLAK_RANGE).provenance)
    }

    @Test
    fun everyRuleResolvesUnderBothBuiltIns() {
        val vision = authorsVision()
        val osada = osadaDefault()

        // A key missing from either resolution is a `getValue` throw waiting to happen at launch.
        RuleKey.entries.forEach { rule ->
            assertTrue(vision.effective(rule) >= 0, "${rule.key} unresolved under Author's Vision")
            assertTrue(osada.effective(rule) >= 0, "${rule.key} unresolved under OSADA Default")
        }
    }

    /**
     * A launch resolves against the LAUNCHED battle's efile, not the one the page held at the click
     * (2026-09-29: standalone Falciu, BASEKORP, ran with attachments off after a battle on an efile
     * without them, while its campaign ran them on).
     */
    @Test
    fun aPendingLaunchResolvesAgainstTheEfileLoadedAfterIt() {
        val profile = RulesetProfileStore.builtIns().first { it.source == RulesetSource.AUTHORS_VISION }
        ActiveRuleset.setPending(profile)

        EfileConfig.setForTest(
            attachmentConfigValue = EfileConfig.AttachmentConfig(false, 0, 0, 25, 30, emptyMap()),
        )
        ActiveRuleset.resolvePending()

        assertEquals(1, ActiveRuleset.currentOrNull()?.effective(RuleKey.ATTACHMENTS))
    }

    /** A later mission of a campaign run keeps the rules locked when the run began. */
    @Test
    fun resolvingWithNothingPendingKeepsTheLockedRuleset() {
        val locked = authorsVision()
        ActiveRuleset.set(locked)
        EfileConfig.setForTest(
            attachmentConfigValue = EfileConfig.AttachmentConfig(false, 0, 0, 25, 30, emptyMap()),
        )
        ActiveRuleset.resolvePending()

        assertEquals(locked, ActiveRuleset.currentOrNull())
    }
}
