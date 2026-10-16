package org.osada

import kotlinx.browser.document
import org.osada.i18n.I18n
import org.osada.i18n.installEnglishUiBundleForTests
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.addPlayer
import org.osada.model.getEliminationWinner
import org.osada.model.getPlayers
import org.osada.scenario.Scenario
import org.osada.ui.MessageDialogs
import org.osada.ui.PauseMenu
import org.osada.ui.briefing.BriefingLocalization
import org.osada.ui.briefing.ScenarioBriefingController
import org.osada.ui.briefing.ScenarioFacts
import org.osada.ui.byId
import org.osada.ui.isVisible
import org.osada.ui.keyboard.CommandRouter
import org.osada.ui.makeHidden
import org.osada.ui.makeVisible
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Battle completion against the local viewpoint, the pause menu, Settings and teardown (game-logic
 * audit GL-01..GL-04, 2026-10-15): the standalone result followed whoever's turn it was, a result
 * from an animation already running opened over the menu, unit hotkeys reached the chips behind
 * Settings, and a briefing still loading reopened after its battle was left.
 */
class BattleResultLifecycleTest {
    private var previousGame: Game? = null

    private fun element(id: String): HTMLElement =
        byId(id) ?: (document.createElement("div") as HTMLElement).also {
            it.id = id
            document.body?.appendChild(it)
        }

    private fun text(id: String): String = byId(id)?.textContent.orEmpty()

    private fun player(
        id: Int,
        type: PlayerType,
    ) = Player().apply {
        this.id = id
        side = id
        this.type = type
    }

    /** A standalone battle: human side 0 against AI side 1, [active] to move, one [survivorSide] unit left. */
    private fun standaloneBattle(
        active: Int,
        survivorSide: Int,
    ): Game {
        val game = Game()
        GameHolder.instance = game
        game.scenario = Scenario("result-test.xml")
        game.gameStarted = true
        val map = game.scenario!!.map
        map.victoryTurns = mutableListOf(10, 15, 20)
        val human = player(0, PlayerType.HUMAN_LOCAL)
        val ai = player(1, PlayerType.AI_LOCAL)
        map.addPlayer(human)
        map.addPlayer(ai)
        map.currentPlayer = if (active == 0) human else ai
        map.units.add(GameUnit(0).apply { this.player = if (survivorSide == 0) human else ai })
        return game
    }

    @BeforeTest
    fun setup() {
        previousGame = GameHolder.instance
        installEnglishUiBundleForTests()
        js("if (typeof window.scenariolist === 'undefined') { window.scenariolist = []; }")
        element("mainbody").style.display = ""
        listOf("ui-message", "startmenu", "smSettings").forEach { makeHidden(element(it).id) }
        element("uiokbut")
        element("title")
        element("message")
    }

    @AfterTest
    fun cleanup() {
        PauseMenu.discardDeferredResult()
        ScenarioBriefingController.close(runCallback = false)
        MessageDialogs.clearDynamicMessages()
        listOf("ui-message", "startmenu", "smSettings").forEach { makeHidden(it) }
        GameHolder.instance?.gameStarted = false
        GameHolder.instance = previousGame
    }

    @Test
    fun aHumanAttackThatLosesTheLastHumanUnitIsADefeat() {
        val game = standaloneBattle(active = 0, survivorSide = 1)
        val winner = game.scenario!!.map.getEliminationWinner()
        assertEquals(1, winner)

        game.handleMoveVictory(winner!!, EndGameType.NO_ENEMY_LEFT)

        assertTrue(game.gameEnded)
        assertEquals(I18n.t("game.outcome.lose"), text("title"))
        assertEquals(I18n.t("game.loss_reason.units").replace("<br>", ""), text("message"))
    }

    @Test
    fun anAiAttackThatLosesTheLastAiUnitIsTheHumansVictory() {
        val game = standaloneBattle(active = 1, survivorSide = 0)

        game.handleMoveVictory(game.scenario!!.map.getEliminationWinner()!!, EndGameType.NO_ENEMY_LEFT)

        assertEquals(I18n.t("game.outcome.brilliant"), text("title"))
        assertTrue(text("message").contains("You have won this scenario"))
    }

    @Test
    fun aHotSeatResultNamesTheWinnerInsteadOfTheActivePlayer() {
        val game = standaloneBattle(active = 0, survivorSide = 1)
        game.scenario!!
            .map
            .getPlayers()[1]
            .type = PlayerType.HUMAN_LOCAL

        game.handleMoveVictory(1, EndGameType.NO_ENEMY_LEFT)

        assertEquals(I18n.t("game.outcome.brilliant"), text("title"))
        assertFalse(text("message").contains("You have won"), "nobody at a hot-seat screen is 'you'")
    }

    @Test
    fun aResultReachedUnderThePauseMenuWaitsForTheReturnToBattle() {
        val game = standaloneBattle(active = 1, survivorSide = 0)
        PauseMenu.opened()
        makeVisible("startmenu")

        // An animation started before the menu opened finishes now.
        game.handleMoveVictory(0, EndGameType.NO_ENEMY_LEFT)

        assertTrue(game.gameEnded, "the battle is decided at once: no later order or check runs")
        assertFalse(isVisible("ui-message"), "no result opens over the menu")
        game.handleMoveVictory(1)
        makeHidden("startmenu")
        PauseMenu.closed()
        assertTrue(isVisible("ui-message"))
        assertEquals(I18n.t("game.outcome.brilliant"), text("title"), "the first result held is the one shown")

        makeHidden("ui-message")
        PauseMenu.closed()
        assertFalse(isVisible("ui-message"), "presented once")
    }

    @Test
    fun aTeardownDropsAResultHeldUnderTheMenu() {
        val game = standaloneBattle(active = 1, survivorSide = 0)
        PauseMenu.opened()
        makeVisible("startmenu")
        game.handleMoveVictory(0)

        game.cleanup()
        makeHidden("startmenu")
        PauseMenu.closed()

        assertFalse(isVisible("ui-message"), "a loaded or restarted battle never shows the old result")
    }

    @Test
    fun settingsOverABattleBlocksUnitOrdersAndHotkeys() {
        val game = standaloneBattle(active = 0, survivorSide = 0)
        assertTrue(game.acceptsOrders)

        makeVisible("smSettings")

        assertEquals(CommandRouter.Scope.CLOSE_ONLY, CommandRouter.scope())
        assertFalse(game.acceptsOrders, "the chips' own check refuses too")
        var done = 0
        element("smSetOkBut").onclick = { done++ }
        assertTrue(CommandRouter.closeTopmostModal(), "Escape leaves Settings through Done")
        assertEquals(1, done, "instead of falling through and opening the pause menu as well")
        makeHidden("smSettings")
        assertTrue(game.acceptsOrders)
    }

    private val facts = ScenarioFacts("OLD BATTLE", "", "", "")
    private val rawBriefing: dynamic get() = js("({ dialogue: [{ id: 'old', speaker: 'Staff', text: 'Old battle' }] })")

    @Test
    fun aTeardownClosesAnOpenBriefingWithoutReleasingTheOldBattle() {
        val game = standaloneBattle(active = 0, survivorSide = 0)
        var finished = false
        ScenarioBriefingController.show("unlocalized-test.json", "old.xml", facts, rawBriefing) { finished = true }
        assertTrue(ScenarioBriefingController.isVisible())

        game.cleanup()

        assertFalse(ScenarioBriefingController.isVisible())
        assertFalse(finished, "BEGIN's callback would release a battle that no longer exists")
        assertFalse(ScenarioBriefingController.reopenLast {}, "nothing of the old briefing is left to reopen")
    }

    /** The briefing's translation load, held so each test decides when it completes. */
    private fun holdingBriefingTranslations(body: (release: () -> Unit) -> Unit) {
        val held = mutableListOf<() -> Unit>()
        val previous = BriefingLocalization.domainLoader
        BriefingLocalization.domainLoader = { _, onReady -> held += onReady }
        try {
            body {
                assertEquals(1, held.size, "exactly one translation load was started")
                held.single()()
            }
        } finally {
            BriefingLocalization.domainLoader = previous
        }
    }

    @Test
    fun aBriefingStillLoadingDoesNotOpenAfterTeardown() {
        val game = standaloneBattle(active = 0, survivorSide = 0)
        holdingBriefingTranslations { release ->
            // A localized campaign domain: its briefing waits for the translation load.
            ScenarioBriefingController.show("forward.json", "forward15-test.xml", facts, rawBriefing) {}
            assertFalse(ScenarioBriefingController.isVisible(), "the load is still pending")

            game.cleanup()
            release()

            assertFalse(ScenarioBriefingController.isVisible(), "a late translation load opens nothing")
        }
    }

    /** Positive control: the same held completion DOES open the briefing when nothing tore it down. */
    @Test
    fun aBriefingStillLoadingOpensWhenItsLoadCompletes() {
        val game = standaloneBattle(active = 0, survivorSide = 0)
        holdingBriefingTranslations { release ->
            ScenarioBriefingController.show("forward.json", "forward15-test.xml", facts, rawBriefing) {}
            assertFalse(ScenarioBriefingController.isVisible(), "the load is still pending")

            release()

            assertTrue(ScenarioBriefingController.isVisible(), "the completed load opens the briefing")
        }
        game.cleanup()
    }
}
