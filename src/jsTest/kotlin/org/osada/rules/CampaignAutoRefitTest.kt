package org.osada.rules

import org.osada.campaign.CampaignEffect
import org.osada.campaign.CampaignEffectApplier
import org.osada.campaign.CampaignEffectParser
import org.osada.campaign.CampaignEffectRecovery
import org.osada.campaign.CampaignEffectSerializer
import org.osada.campaign.CampaignNarrative
import org.osada.campaign.EffectOutcome
import org.osada.campaign.OwedRetryMoment
import org.osada.hero.HeroCampaign
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.Transport
import org.osada.rules.ruleset.ActiveRuleset
import org.osada.rules.ruleset.RuleKey
import org.osada.rules.ruleset.RulesetProfileStore
import org.osada.rules.ruleset.RulesetResolver
import org.osada.rules.ruleset.RulesetSource
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Open General's free refit between campaign battles (`rules/CampaignAutoRefit`, schema 18).
 *
 * The case that motivated it: `forward1` (Finland) -> `forward2` (Pocket of Minsk). OG refits the
 * army for free at that transition, `forward2` gives the Soviet side no prestige per turn, and
 * OSADA's paid tray refit left a player who kept every unit unable to restore them.
 */
class CampaignAutoRefitTest {
    @BeforeTest
    fun setup() {
        ActiveRuleset.resetForTest()
        CampaignNarrative.reset()
        Equipment.putEquipment(
            EQID,
            EquipmentData().apply {
                name = "Test Rifles"
                cost = 10
                ammo = 6
                fuel = 4
            },
        )
    }

    @AfterTest
    fun teardown() {
        ActiveRuleset.resetForTest()
        CampaignNarrative.reset()
        HeroCampaign.reset()
    }

    @Test
    fun offInOsadaDefaultAndDeferredToTheCampaignInAuthorsVision() {
        assertEquals(0, resolved(RulesetSource.OSADA_DEFAULT).effective(RuleKey.CAMPAIGN_AUTO_REFIT))
        assertEquals(1, resolved(RulesetSource.AUTHORS_VISION).effective(RuleKey.CAMPAIGN_AUTO_REFIT))
        assertFalse(CampaignAutoRefit.enabled(), "with nothing resolved the call-site default is the paid refit")
    }

    @Test
    fun theCampaignRecordCanSwitchItOffAndSaysNothingByDefault() {
        assertTrue(CampaignAutoRefit.authoredFor(js("({scenario: 'forward2.xml'})")))
        assertTrue(
            CampaignAutoRefit.authoredFor(js("({scenario: 'forward26.xml', autorefit: false})")),
            "the supply half still runs: OG's auto-supply is a separate switch",
        )
        assertFalse(CampaignAutoRefit.authoredFor(js("({autorefit: false, autosupply: false})")))
        assertTrue(CampaignAutoRefit.authoredFor(null), "no record is OG's default, not a refusal")
    }

    /** `n_willhelmsh`: OG refits it, but the story lets the player trade for a full resupply. */
    @Test
    fun aStoryResupplyChoiceKeepsTheDecisionWithThePlayer() {
        val record =
            js(
                "({scenario: 'n_willhelmsh.xml', briefing: {dialogue: [" +
                    "{id: 'intro'}," +
                    "{choices: [{effects: [{type: 'prestige', amount: 100}]}," +
                    "{effects: [{type: 'resupply', strength: 10, refuel: true, rearm: true}]}]}" +
                    "]}})",
            )
        val flagsOnly = js("({briefing: {dialogue: [{choices: [{effects: [{type: 'setFlag', flag: 'x'}]}]}]}})")

        assertFalse(CampaignAutoRefit.authoredFor(record))
        assertTrue(CampaignAutoRefit.authoredFor(flagsOnly), "only a resupply choice takes the refit away")
    }

    @Test
    fun theArmyComesBackWholeAndNothingIsCharged() {
        val owner = player(prestige = 1000)
        val battered = unit(owner, strength = 3, ammo = 0, fuel = 1)
        val overstrength = unit(owner, strength = 12, ammo = 6, fuel = 4)

        val changed = CampaignAutoRefit.apply(owner)

        assertEquals(1, changed)
        assertEquals(10, battered.strength)
        assertEquals(6, battered.ammo)
        assertEquals(4, battered.fuel)
        assertEquals(12, overstrength.strength, "an overstrength formation keeps its extra points")
        assertEquals(1000, owner.prestige, "OG's auto-refit is free")
    }

    /** `rhu`: the refit is off for every battle and the supply for one -- the halves are separate. */
    @Test
    fun theRecordSwitchesStrengthAndSupplySeparately() {
        val owner = player(prestige = 0)
        val noRefit = unit(owner, strength = 3, ammo = 0, fuel = 1)
        CampaignAutoRefit.apply(owner, js("({autorefit: false})"))
        assertEquals(3, noRefit.strength)
        assertEquals(6, noRefit.ammo)

        val noSupply = unit(owner, strength = 3, ammo = 0, fuel = 1)
        CampaignAutoRefit.apply(owner, js("({autosupply: false})"))
        assertEquals(10, noSupply.strength)
        assertEquals(0, noSupply.ammo)
        assertEquals(1, noSupply.fuel)
    }

    @Test
    fun theDestroyedStayDestroyed() {
        val owner = player(prestige = 0)
        val lost = unit(owner, strength = 0).apply { destroyed = true }

        CampaignAutoRefit.apply(owner)

        assertEquals(0, lost.strength)
    }

    /** The queued effect must survive a save made between the transition and the next battle. */
    @Test
    fun theQueuedEffectRoundTripsThroughTheSaveFormat() {
        val effect = CampaignEffect.AutoRefit(CampaignAutoRefit.effectId(0, "forward1.xml", "forward2.xml"))

        val reread = CampaignEffectParser.parseSingle(CampaignEffectSerializer.serialize(effect))

        assertIs<CampaignEffect.AutoRefit>(reread)
        assertEquals("og-autorefit:0:forward1.xml>forward2.xml", reread.id)
    }

    /** Reloading inside the next battle must not refit the army a second time. */
    @Test
    fun itAppliesOnceEvenIfTheLoadHandlerRunsAgain() {
        val owner = player(prestige = 0)
        val formation = unit(owner, strength = 4)
        CampaignNarrative.queueForNextScenario(
            "forward2.xml",
            listOf(CampaignEffect.AutoRefit(CampaignAutoRefit.effectId(0, "forward1.xml", "forward2.xml"))),
        )

        CampaignNarrative.consumePendingFor("forward2.xml", owner)
        formation.strength = 5
        CampaignNarrative.consumePendingFor("forward2.xml", owner)

        assertEquals(5, formation.strength, "the second pass found nothing queued")
    }

    /**
     * `rcampdfr`: a defeat in `rcampper` loops back to `rcampper`. The outcome ledger records each
     * scenario file once per run, so the refit must not depend on it -- every real transition,
     * including the second pass over the same pair, gets its own refit.
     */
    @Test
    fun aReplayedMissionStillRefitsTheArmyOnItsNextTransition() {
        val owner = player(prestige = 0)
        val formation = unit(owner, strength = 4)
        val ledger = CampaignNarrative.state.effects

        repeat(2) { pass ->
            val effect = CampaignAutoRefit.nextEffect(ledger, "rcampper.xml", "rcampper.xml")
            assertIs<CampaignEffect.AutoRefit>(effect, "pass $pass must queue a refit")
            CampaignNarrative.queueForNextScenario("rcampper.xml", listOf(effect))
            CampaignNarrative.consumePendingFor("rcampper.xml", owner)
            assertEquals(10, formation.strength, "pass $pass refitted")
            formation.strength = 4
        }
    }

    /** The move-capture and end-turn paths can both complete one battle: one refit, not two. */
    @Test
    fun aDuplicateCompletionOfTheSameBattleQueuesNothingMore() {
        val ledger = CampaignNarrative.state.effects
        val first = CampaignAutoRefit.nextEffect(ledger, "forward1.xml", "forward2.xml")
        CampaignNarrative.queueForNextScenario("forward2.xml", listOfNotNull(first))

        assertEquals(null, CampaignAutoRefit.nextEffect(ledger, "forward1.xml", "forward2.xml"))
    }

    /**
     * A refit that throws partway through the army is undone entirely, transports included: the
     * first formation's transport had already been topped up by `refillAmmoFuel` when the second
     * formation failed (antipattern fix review 2026-10-16).
     */
    @Test
    fun aRefitThatFailsHalfwayLeavesEveryFormationAndTransportAsItWas() {
        Equipment.putEquipment(
            TRANSPORT_EQID,
            EquipmentData().apply {
                ammo = 8
                fuel = 40
            },
        )
        val owner = player(prestige = 0)
        val first = unit(owner, strength = 5, ammo = 1, fuel = 2)
        first.transport =
            Transport(TRANSPORT_EQID).apply {
                ammo = 1
                fuel = 2
            }
        val second = unit(owner, strength = 4)
        // The real refit reaches the second formation only after it has refitted the first.
        failReadingStrengthOnceRefitted(second, first)

        val outcomes =
            CampaignEffectApplier.apply(
                listOf(CampaignEffect.AutoRefit("refit")),
                owner,
                CampaignNarrative.state,
            )

        assertIs<EffectOutcome.Failed>(outcomes.single())
        assertEquals(listOf(5, 1, 2), listOf(first.strength, first.ammo, first.fuel))
        assertEquals(
            listOf(1, 2),
            listOf(first.transport?.ammo, first.transport?.fuel),
            "the transport rolled back too",
        )
    }

    /**
     * A refit that failed on entering B is owed by the run; it must not read as "B -> C already queued
     * its refit", or every later transition loses its refit (antipattern fix review 2026-10-16).
     */
    @Test
    fun aFailedRefitDoesNotStopTheNextTransitionsRefit() {
        val owner = player(prestige = 0)
        val formation = unit(owner, strength = 4)
        val ledger = CampaignNarrative.state.effects
        CampaignNarrative.queueForNextScenario(
            "b.xml",
            listOfNotNull(CampaignAutoRefit.nextEffect(ledger, "a.xml", "b.xml")),
        )
        CampaignEffectApplier.faultInjectionForTest = { _, _ -> throw IllegalStateException("injected") }
        try {
            CampaignNarrative.consumePendingFor("b.xml", owner)
        } finally {
            CampaignEffectApplier.faultInjectionForTest = null
        }
        assertEquals(1, ledger.owed.size, "B's refit is owed")

        val next = CampaignAutoRefit.nextEffect(ledger, "b.xml", "c.xml")
        assertIs<CampaignEffect.AutoRefit>(next, "B -> C still gets its own refit")
        CampaignNarrative.queueForNextScenario("c.xml", listOf(next))
        CampaignEffectRecovery.retryOwed("c.xml", owner, OwedRetryMoment.BATTLE_LOAD)
        CampaignNarrative.consumePendingFor("c.xml", owner)

        assertEquals(10, formation.strength)
        assertTrue(ledger.owed.isEmpty() && ledger.pending.isEmpty(), "nothing is left owed or queued")
    }

    private fun failReadingStrengthOnceRefitted(
        unit: GameUnit,
        refittedFirst: GameUnit,
    ) {
        var stored = unit.strength
        val property: dynamic = js("({})")
        property.get = {
            if (refittedFirst.strength == 10) throw IllegalStateException("injected second-formation failure")
            stored
        }
        property.set = { value: Int -> stored = value }
        js("Object.defineProperty")(unit, "strength", property)
    }

    private fun resolved(source: RulesetSource) =
        RulesetResolver.resolve(RulesetProfileStore.builtIns().first { it.source == source })

    private fun player(prestige: Int) =
        Player().apply {
            id = 0
            this.prestige = prestige
        }

    private fun unit(
        owner: Player,
        strength: Int,
        ammo: Int = 6,
        fuel: Int = 4,
    ) = GameUnit(EQID).apply {
        this.owner = owner.id
        player = owner
        this.strength = strength
        this.ammo = ammo
        this.fuel = fuel
        isDeployed = false
        owner.addCoreUnit(this)
    }

    private companion object {
        const val EQID = 9_701
        const val TRANSPORT_EQID = 9_702
    }
}
