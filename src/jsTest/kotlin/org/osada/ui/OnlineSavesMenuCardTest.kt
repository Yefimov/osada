package org.osada.ui

import kotlinx.browser.document
import org.osada.account.AccountProfile
import org.osada.account.AccountServerConfig
import org.osada.account.OnlineAccount
import org.osada.i18n.installEnglishUiBundleForTests
import org.w3c.dom.HTMLElement
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class OnlineSavesMenuCardTest {
    private val google = AccountServerConfig(enabled = true, signupEnabled = true, providers = listOf("google"))

    @BeforeTest
    fun setup() {
        installEnglishUiBundleForTests()
        document.body!!.appendChild(document.createElement("div").also { it.id = "smMain" })
    }

    @AfterTest
    fun teardown() {
        OnlineSavesPanel.close()
        OnlineAccount.apply(AccountServerConfig.OFF, null)
        document.getElementById("smMain")?.remove()
    }

    private fun card(): HTMLElement {
        OnlineSavesMenuCard.build()
        return assertNotNull(document.getElementById("smOnlineSaves") as? HTMLElement)
    }

    private fun part(name: String): String =
        (document.querySelector("#smOnlineSaves .osada-online-card__$name") as HTMLElement).textContent.orEmpty()

    @Test
    fun theCardStaysHiddenWhileTheServerOffersNoAccounts() {
        val card = card()
        OnlineAccount.apply(AccountServerConfig.OFF, null)
        assertEquals("none", card.style.display)
        OnlineAccount.apply(google, null)
        assertEquals("", card.style.display)
    }

    @Test
    fun aGuestIsOfferedSignIn() {
        val card = card()
        OnlineAccount.apply(google, null)
        assertEquals("Online saves", part("title"))
        assertTrue(part("text").contains("Google"), part("text"))
        assertEquals("Sign in or sign up", part("action"))
        assertFalse(card.classList.contains("osada-online-card--signed-in"))
    }

    @Test
    fun aSignedInPlayerSeesTheSyncStatusInsteadOfTheOffer() {
        val card = card()
        OnlineAccount.apply(
            google,
            AccountProfile("a_1", "csrf", 0.0, 0.0, 1, 0.0, 1024.0, emptyList()),
        )
        assertEquals(OnlineSavesSync.statusText(), part("text"))
        assertEquals("Manage", part("action"))
        assertTrue(card.classList.contains("osada-online-card--signed-in"))
    }
}
