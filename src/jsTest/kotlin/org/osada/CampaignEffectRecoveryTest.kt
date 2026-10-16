package org.osada

import kotlinx.browser.document
import kotlinx.browser.window
import org.osada.campaign.CampaignEffect
import org.osada.campaign.CampaignEffectApplier
import org.osada.campaign.CampaignEffectRecovery
import org.osada.campaign.CampaignNarrative
import org.osada.campaign.CampaignNarrativeState
import org.osada.campaign.EffectOutcome
import org.osada.campaign.OwedRetryMoment
import org.osada.campaign.OwedRetryMoment.BATTLE_RESTORE
import org.osada.campaign.PendingEffect
import org.osada.campaign.appliedIds
import org.osada.model.Equipment
import org.osada.model.EquipmentTestTransport
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.getPlayer
import org.osada.model.initDossier
import org.osada.model.resetEquipment
import org.osada.ui.MessageDialogs
import org.osada.ui.byId
import org.w3c.dom.HTMLElement
import kotlin.js.Promise
import kotlin.js.json
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A campaign effect that fails is neither reported as applied nor lost (antipattern review
 * 2026-10-16, finding 2). Before, the id was marked applied before the effect ran and a catch-all
 * swallowed the failure, so a choice whose reward threw looked committed and its retry credited
 * nothing.
 */
class CampaignEffectRecoveryTest {
    private val scenario = "n_kiel.xml"
    private val reward = CampaignEffect.Prestige("kiel.choice.reward", 200)
    private val nextVisitReward = CampaignEffect.Prestige("bizerte.next_visit.reward", 300)

    private fun playerWithUnit(): Player =
        Player().apply {
            prestige = 100
            setCoreUnitList(listOf(GameUnit(1).apply { experience = 50 }))
        }

    /** Stands in for an effect that changes part of the army and then throws. */
    private fun failHalfway() {
        CampaignEffectApplier.faultInjectionForTest = { _, player ->
            val army = checkNotNull(player)
            army.prestige = 9999
            army.getCoreUnitList().first().experience = 299
            army.setCoreUnitList(army.getCoreUnitList() + GameUnit(2))
            throw IllegalStateException("injected")
        }
    }

    private fun choose(player: Player) =
        CampaignNarrative.commitChoice(scenario, "line", "spare", listOf("spare", "shoot"), listOf(reward), player)

    @BeforeTest
    fun setUp() {
        CampaignNarrative.reset()
        if (byId("mainbody") == null) {
            val container = document.createElement("div") as HTMLElement
            container.id = "mainbody"
            document.body?.appendChild(container)
        }
        MessageDialogs.clearDynamicMessages()
    }

    @AfterTest
    fun tearDown() {
        CampaignEffectApplier.faultInjectionForTest = null
        MessageDialogs.clearDynamicMessages()
        CampaignNarrative.reset()
    }

    @Test
    fun aFailedEffectIsNotMarkedAppliedAndWhatItBeganIsUndone() {
        val state = CampaignNarrativeState()
        val player = playerWithUnit()
        val unit = player.getCoreUnitList().single()
        failHalfway()

        val outcomes = CampaignEffectApplier.apply(listOf(reward), player, state)

        assertTrue(outcomes.single() is EffectOutcome.Failed)
        assertTrue(outcomes.appliedIds().isEmpty(), "a failure is not reported as an application")
        assertFalse(state.effects.isApplied(reward.id), "a failed effect stays owed")
        assertEquals(100, player.prestige, "prestige rolled back")
        assertEquals(50, unit.experience, "experience rolled back")
        assertEquals(listOf(unit), player.getCoreUnitList(), "the roster rolled back")
    }

    @Test
    fun oneFailureDoesNotUndoTheOtherEffectsOfTheSameList() {
        val state = CampaignNarrativeState()
        val player = playerWithUnit()
        val flag = CampaignEffect.SetFlag("kiel.flag", "spared")
        CampaignEffectApplier.faultInjectionForTest = { effect, _ ->
            if (effect === reward) throw IllegalStateException("injected")
        }

        val outcomes = CampaignEffectApplier.apply(listOf(flag, reward), player, state)

        assertEquals(listOf("kiel.flag"), outcomes.appliedIds())
        assertTrue(state.effects.isApplied("kiel.flag"))
        assertFalse(state.effects.isApplied(reward.id))
    }

    @Test
    fun aMissingEquipmentGrantIsStillConsumedAsADeliberateSkip() {
        val state = CampaignNarrativeState()
        val grant = CampaignEffect.GrantUnit("g", 999999, 0, 10)
        val outcomes = CampaignEffectApplier.apply(listOf(grant), Player(), state)

        assertTrue(outcomes.single() is EffectOutcome.Skipped)
        assertTrue(state.effects.isApplied("g"), "the authoring contract consumes a dead reference once")
    }

    @Test
    fun aChoiceWhoseRewardFailedStaysOwedAndIsCreditedOnceOnRetry() {
        val player = playerWithUnit()
        failHalfway()

        assertTrue(choose(player))

        assertEquals(100, player.prestige)
        assertEquals(
            listOf(PendingEffect(scenario, reward)),
            CampaignNarrative.state.effects.owed,
            "the reward is owed",
        )
        assertTrue(
            CampaignNarrative.state.effects.pending
                .isEmpty(),
            "and not mistaken for a transition's queue",
        )
        assertNotNull(byId("uiMessageBoxDynamic"), "the player is told, not only the console")

        // The choice itself is committed: choosing again does not re-run its effects.
        CampaignEffectApplier.faultInjectionForTest = null
        assertFalse(choose(player))
        assertEquals(100, player.prestige)

        // The next battle load or restore retries it, once -- in any battle of the run.
        assertEquals(
            listOf(reward.id),
            CampaignEffectRecovery.retryOwed(nextBattle, player, OwedRetryMoment.BATTLE_LOAD),
        )
        assertEquals(300, player.prestige)
        assertTrue(CampaignEffectRecovery.retryOwed(nextBattle, player, OwedRetryMoment.BATTLE_LOAD).isEmpty())
        assertEquals(300, player.prestige, "credited exactly once")
    }

    @Test
    fun anOwedEffectSurvivesASaveAndTheRestoreAppliesIt() {
        val player = playerWithUnit()
        CampaignNarrative.queueForNextScenario(scenario, listOf(reward))
        failHalfway()

        assertTrue(CampaignNarrative.consumePendingFor(scenario, player).isEmpty())
        assertEquals(100, player.prestige)

        val saved = JSON.stringify(CampaignNarrative.snapshot())
        assertTrue(saved.contains("\"owed\""), saved)
        CampaignNarrative.reset()
        CampaignNarrative.restore(JSON.parse(saved))
        CampaignEffectApplier.faultInjectionForTest = null

        assertEquals(listOf(reward.id), CampaignEffectRecovery.retryOwed(scenario, player, BATTLE_RESTORE))
        assertEquals(300, player.prestige)

        val resaved = JSON.stringify(CampaignNarrative.snapshot())
        assertFalse(resaved.contains("\"owed\""), "nothing owed, so the key is not written")
        CampaignNarrative.restore(JSON.parse(resaved))
        assertTrue(
            CampaignEffectRecovery.retryOwed(scenario, player, BATTLE_RESTORE).isEmpty(),
            "applied, so not applied again",
        )
        assertEquals(300, player.prestige)
    }

    private val arrivalRefit = CampaignEffect.AutoRefit("og-autorefit:0:n_hamburg.xml>n_kiel.xml")
    private val nextBattle = "n_willhelmsh.xml"
    private val owed get() = CampaignNarrative.state.effects.owed

    /** Owes [effects] as failed on entering [scenario], as the pending pass of a fresh load does. */
    private fun oweOnArrival(
        player: Player,
        vararg effects: CampaignEffect,
    ) {
        CampaignNarrative.queueForNextScenario(scenario, effects.toList())
        CampaignEffectApplier.faultInjectionForTest = { _, _ -> throw IllegalStateException("injected") }
        try {
            CampaignNarrative.consumePendingFor(scenario, player)
        } finally {
            CampaignEffectApplier.faultInjectionForTest = null
        }
        MessageDialogs.clearDynamicMessages()
    }

    private fun damagedFormation(player: Player): GameUnit {
        val unit = GameUnit(1).apply { strength = 4 }
        player.setCoreUnitList(listOf(unit))
        return unit
    }

    /**
     * The refit on arrival belongs to the start of its battle. A restore of that battle under way
     * must not hand out a free refit at turn 6; the battle's start -- Restart Mission, or a reload
     * during the briefing -- still delivers it (review of the owed-effect fix, 2026-10-16).
     */
    @Test
    fun anArrivalRefitIsDeliveredOnlyAtTheStartOfItsBattle() {
        val player = Player()
        val unit = damagedFormation(player)
        oweOnArrival(player, arrivalRefit)

        assertTrue(CampaignEffectRecovery.retryOwed(scenario, player, OwedRetryMoment.BATTLE_RESTORE).isEmpty())
        assertEquals(4, unit.strength, "no refit in the middle of the battle")
        assertEquals(listOf(PendingEffect(scenario, arrivalRefit)), owed, "still owed, for its battle's start")

        assertEquals(
            listOf(arrivalRefit.id),
            CampaignEffectRecovery.retryOwed(scenario, player, OwedRetryMoment.OPENING_RESTORE),
        )
        assertEquals(10, unit.strength)
        assertTrue(owed.isEmpty())
    }

    /**
     * An effect of one battle's opening is never carried into another battle, where it would run
     * under that battle's record -- refitting where the author switched the refit off, or before a
     * briefing whose own resupply choice it would make worthless. A run-wide reward -- prestige,
     * experience -- still is.
     */
    @Test
    fun anOpeningEffectIsDroppedWhenTheNextBattleLoadsWhileARewardCarriesOver() {
        val player = Player().apply { prestige = 100 }
        val unit = damagedFormation(player)
        val briefingResupply =
            CampaignEffect.Resupply("kiel.choice.resupply", strength = 10, refuel = true, rearm = true)
        val experience = CampaignEffect.GrantExperience("kiel.choice.experience", 50, null)
        oweOnArrival(player, arrivalRefit, briefingResupply, reward, experience)

        assertEquals(
            listOf(reward.id, experience.id),
            CampaignEffectRecovery.retryOwed(nextBattle, player, OwedRetryMoment.OPENING_RESTORE),
            "the rewards land in any battle of the run",
        )
        assertEquals(300, player.prestige)
        assertEquals(50, unit.experience, "experience is never lost between missions")
        assertEquals(4, unit.strength, "another battle's start is not this battle's")
        assertEquals(
            listOf(arrivalRefit.id, briefingResupply.id),
            owed.map { it.effect.id },
            "kept owed until a battle load settles it",
        )

        CampaignEffectRecovery.retryOwed(nextBattle, player, OwedRetryMoment.BATTLE_LOAD)

        assertEquals(4, unit.strength, "neither the refit nor the resupply reaches the next battle")
        assertEquals(300, player.prestige, "and the rewards are not paid twice")
        assertEquals(50, unit.experience)
        assertTrue(owed.isEmpty(), "dropped, not owed for ever")
        assertFalse(CampaignNarrative.state.effects.isApplied(arrivalRefit.id), "dropped is not applied")
    }

    /** A retry that fails again stays owed where it was first owed, and does not notify again. */
    @Test
    fun aRetryThatFailsAgainKeepsItsOriginAndIsNotAnnouncedTwice() {
        val player = Player()
        damagedFormation(player)
        oweOnArrival(player, arrivalRefit)
        CampaignEffectApplier.faultInjectionForTest = { _, _ -> throw IllegalStateException("still broken") }

        assertTrue(CampaignEffectRecovery.retryOwed(scenario, player, OwedRetryMoment.OPENING_RESTORE).isEmpty())

        assertEquals(listOf(PendingEffect(scenario, arrivalRefit)), owed)
        assertNull(byId("uiMessageBoxDynamic"), "the player was told when it first failed")
    }

    /** Every effect type is placed on one side; the ones that change the army at a moment are opening-bound. */
    @Test
    fun effectsThatOnlyMeanSomethingAtTheOpeningAreBoundToIt() {
        listOf(
            CampaignEffect.Prestige("p", 1),
            CampaignEffect.GrantUnit("g", 1, 0, 10),
            CampaignEffect.GrantExperience("x", 10, null),
            CampaignEffect.SetFlag("s", "f"),
            CampaignEffect.ClearFlag("c", "f"),
        ).forEach { assertFalse(CampaignEffectRecovery.bindsToOpening(it), "$it carries over") }
        listOf(
            arrivalRefit,
            CampaignEffect.Resupply("r", null, refuel = true, rearm = true),
            CampaignEffect.Route("route", 2),
        ).forEach { assertTrue(CampaignEffectRecovery.bindsToOpening(it), "$it is bound to its opening") }
    }

    /**
     * End to end through the real restore: a save whose narrative still owes a failed effect is
     * credited once when restored (`Game.setupGameState`), and the narrative no longer owes it.
     *
     * The same save also queues a transition effect for a LATER visit of this very scenario (a
     * campaign looping back, saved between the result and the next load). Matched by file name it
     * looks like this battle's; a restore must leave it for that visit's fresh load.
     */
    @Test
    fun restoringABattleThatOwesAnEffectAppliesIt(): Promise<Unit> {
        val raw = bizerteSaveOwing(reward)
        val savedPrestige =
            raw.players
                .unsafeCast<Array<dynamic>>()
                .first { it.id == 0 }
                .prestige as Int
        return restore(raw) { game ->
            assertEquals(
                savedPrestige + 200,
                game.scenario
                    ?.map
                    ?.getPlayer(0)
                    ?.prestige,
            )
            assertTrue(CampaignNarrative.state.effects.isApplied(reward.id))
            assertTrue(owed.isEmpty())
            assertEquals(
                listOf(nextVisitReward),
                CampaignNarrative.state.effects.pending
                    .map { it.effect },
            )
        }
    }

    /**
     * The same restore with an effect of the battle's OPENING owed -- here the route its briefing
     * chose: a save of the battle under way leaves it owed, and the Restart Mission checkpoint of
     * that battle (`MissionRestartCheckpoint.MISSION_START_KEY`) delivers it.
     */
    @Test
    fun aRestoreDeliversAnOpeningEffectOnlyFromTheBattlesStart(): Promise<Unit> {
        val routeChoice = CampaignEffect.Route("kiel.choice.route", 1)
        val underWay = bizerteSaveOwing(routeChoice)
        val atStart = bizerteSaveOwing(routeChoice)
        atStart[MissionRestartCheckpoint.MISSION_START_KEY] = true
        return restore(underWay) {
            assertEquals(null, CampaignNarrative.state.route.peek(), "not applied in the middle of the battle")
            assertEquals(listOf(routeChoice), owed.map { it.effect })
        }.then {
            restore(atStart) {
                assertEquals(1, CampaignNarrative.state.route.peek(), "the battle's start applies it")
                assertTrue(owed.isEmpty())
            }
        }.then { }
    }

    /** Restores [raw] through `GameState.restoreFromString`, as play does, then runs [check]. */
    private fun restore(
        raw: dynamic,
        check: (Game) -> Unit,
    ): Promise<Unit> {
        Equipment.resetEquipment()
        EquipmentTestTransport.installMissingFilesAsEmpty()
        val restoreCampaignServing = serveOwedEffectCampaign()
        js(
            """
            if (typeof window.scenariolist === 'undefined') {
                window.scenariolist = [
                    ['Test Theater'],
                    ['bizerte.xml','Bizerte','Bizerte scenario',[],[],'eqp-adlerkorps']
                ];
            }
        """,
        )
        val previousGame = GameHolder.instance
        val game = Game()
        game.state = GameState(game)
        return Promise<Unit> { resolve, reject ->
            val loaded =
                game.state?.restoreFromString(JSON.stringify(raw)) {
                    try {
                        assertTrue(game.campaign != null, "restored as a campaign battle")
                        check(game)
                        resolve(Unit)
                    } catch (e: Throwable) {
                        reject(e)
                    }
                }
            if (loaded != true) reject(Throwable("restoreFromString returned false"))
        }.finally {
            restoreCampaignServing()
            game.campaign = null
            GameHolder.instance = previousGame
        }
    }

    /** The Bizerte fixture as a campaign save that owes the failed [effect] and has [nextVisitReward]
     *  queued for the next visit of the same scenario. */
    private fun bizerteSaveOwing(effect: CampaignEffect): dynamic {
        val raw = JSON.parse<dynamic>(BIZERTE_SAVE_JSON)
        raw.fmt = GameStateSerializer.SAVE_FORMAT_VERSION
        val battle = raw.scenario.file as String
        CampaignNarrative.reset()
        CampaignNarrative.queueForNextScenario(battle, listOf(effect))
        CampaignEffectApplier.faultInjectionForTest = { _, _ -> throw IllegalStateException("injected") }
        try {
            CampaignNarrative.consumePendingFor(battle, Player())
        } finally {
            CampaignEffectApplier.faultInjectionForTest = null
        }
        MessageDialogs.clearDynamicMessages()
        CampaignNarrative.queueForNextScenario(battle, listOf(nextVisitReward))
        raw.campaign =
            json(
                "id" to 0,
                "file" to "owed-effect-test.json",
                "difficulty" to 0,
                "scenario" to 0,
                "narrative" to CampaignNarrative.snapshot(),
            )
        val campaignPlayer = raw.players.unsafeCast<Array<dynamic>>().first { it.id == 0 }
        // The fixture is a standalone save, whose players carry no dossier; a campaign player does.
        campaignPlayer.dossier = Player().apply { initDossier() }.dossier
        CampaignNarrative.reset()
        return raw
    }

    /**
     * A listed campaign, so its record loads asynchronously as in play (an unlisted one calls back
     * inside the `Campaign` constructor, before the restore has assigned `game.campaign`), whose
     * record holds one scenario, served from a data: URL since Karma serves no files. Returns what
     * puts the page back.
     */
    private fun serveOwedEffectCampaign(): () -> Unit {
        val page: dynamic = window
        val previousList = page.campaignlist
        page.campaignlist = js("[{file: 'owed-effect-test.json', prestige: 0, title: 'Owed', flag: 0}]")
        val prototype: dynamic = js("XMLHttpRequest.prototype")
        val realOpen = prototype.open
        prototype.open =
            js(
                """
                (function (realOpen) {
                    return function (method, url) {
                        var args = Array.prototype.slice.call(arguments);
                        if (String(url).indexOf('owed-effect-test.json') >= 0) {
                            var record = '[{"id":0,"scenario":"ocampbiz.xml"}]';
                            args[1] = 'data:application/json,' + encodeURIComponent(record);
                        }
                        return realOpen.apply(this, args);
                    };
                })
            """,
            )(realOpen)
        return {
            prototype.open = realOpen
            page.campaignlist = previousList
        }
    }
}
