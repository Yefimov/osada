package org.osada.ui

import org.osada.account.OnlineAccount
import org.osada.cloud.CloudSync
import org.osada.i18n.I18n
import org.w3c.dom.HTMLElement

/**
 * A small text card under the main menu's language switch: a guest is offered sign-in, a signed-in
 * player sees the sync status. Both buttons open [OnlineSavesPanel], which carries the retention
 * notice and the provider buttons, so the card never starts a sign-in on its own. Hidden while the
 * server offers no accounts; text only, no provider name or picture (the server stores none).
 */
internal object OnlineSavesMenuCard {
    private const val CARD_ID = "smOnlineSaves"

    fun build() {
        if (byId(CARD_ID) != null) return
        val parent = byId("smMain") ?: return
        val card = addTag(parent, "section")
        card.id = CARD_ID
        card.className = "osada-online-card"
        card.style.display = "none"
        card.setAttribute("aria-labelledby", "$CARD_ID-title")
        val title = addTag(card, "div")
        title.id = "$CARD_ID-title"
        title.className = "osada-online-card__title"
        val text = addTag(card, "p")
        text.className = "osada-online-card__text"
        val action = addTag(card, "button")
        action.className = "osada-online-card__action"
        action.setAttribute("type", "button")
        action.onclick = { OnlineSavesPanel.open() }
        OnlineAccount.onChange(::refresh)
        CloudSync.onChange(::refresh)
        I18n.onLanguageChanged(::refresh)
        refresh()
    }

    fun refresh() {
        val card = byId(CARD_ID) ?: return
        card.style.display = if (OnlineAccount.config.enabled) "" else "none"
        val signedIn = OnlineAccount.signedIn
        part(card, "title").textContent = I18n.t("account.card.title")
        part(card, "text").textContent =
            if (signedIn) OnlineSavesSync.statusText() else I18n.t("account.card.guest")
        part(card, "action").textContent = I18n.t(if (signedIn) "account.card.manage" else "account.card.sign_in")
        card.classList.toggle("osada-online-card--signed-in", signedIn)
    }

    private fun part(
        card: HTMLElement,
        name: String,
    ): HTMLElement = card.querySelector(".osada-online-card__$name") as HTMLElement
}
