package org.osada.campaign

import org.osada.i18n.I18n
import org.osada.ui.MessageDialogs

/**
 * Tells the player that a campaign effect failed and is still owed (`CampaignNarrative`), instead
 * of only warning on the console. Queued like any announcement, so a briefing or the pause menu
 * that is up when the failure happens holds it until the player can read it.
 *
 * [boundToOpening] picks the wording for an effect that only this battle's opening can still
 * deliver (`CampaignEffectRecovery.bindsToOpening`): promising "next time" would be untrue for it.
 */
internal object CampaignEffectFailureNotice {
    fun show(boundToOpening: Boolean) {
        MessageDialogs.messageDynamic(
            I18n.t("$KEY.title"),
            I18n.t(if (boundToOpening) "$KEY.body_opening" else "$KEY.body"),
        )
    }

    private const val KEY = "game.campaign.effect_failed"
}
