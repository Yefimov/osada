package org.osada.ui.briefing

// Split from ScenarioBriefingController.kt (function-count limit).

/**
 * Drops the briefing of a battle being torn down (`Game.cleanup`): an open sheet closes WITHOUT its
 * finish callback, which would release a battle that no longer exists, and [clearLast] invalidates
 * any load still waiting on its translations -- [ScenarioBriefingController.show] and `reopenLast`
 * check the source when the load returns. A late load used to open the abandoned briefing over the
 * next screen (game-logic audit GL-04, 2026-10-15).
 *
 * Teardown only. A restored battle's own outcome prompt is opened after `cleanup` and must survive
 * (`settleRestoredBattle`'s OUTCOME_PENDING branch).
 */
internal fun ScenarioBriefingController.discardForTeardown() {
    clearLast()
    if (isVisible()) close(runCallback = false)
}
