package org.osada.multiplayer.ui

import kotlinx.browser.window
import org.osada.i18n.I18n
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement

/**
 * Inviting players into a room (`pending-features.md` UX-3): the code, and a link to this same site
 * that prefills it on the Join card. The link carries the room code and nothing else -- never a
 * participant's reconnect credential -- so whoever opens it still goes through normal admission,
 * and a full, closed or incompatible room refuses them there with its own message. Manual entry of
 * the code always remains.
 */
internal object RoomInvitation {
    private const val FRAGMENT = "#osada-join="
    private const val FEEDBACK_MILLIS = 2500
    private val code = Regex("^[A-Z2-9]{6}$")

    /** A code read from the address bar at boot, until the Join card takes it. */
    private var pending: String? = null

    /** The room code in [hash], or null. Pure, for tests. */
    fun parse(hash: String): String? =
        hash
            .takeIf { it.startsWith(FRAGMENT) }
            ?.removePrefix(FRAGMENT)
            ?.trim()
            ?.uppercase()
            ?.takeIf(code::matches)

    /** The invitation for [roomCode] at [base] (origin, path and query of this page). Pure. */
    fun link(
        base: String,
        roomCode: String,
    ): String = base.substringBefore('#') + FRAGMENT + roomCode

    /** Reads an invitation once at boot and removes it from the address bar, like the account redirect. */
    fun consume() {
        pending = parse(window.location.hash) ?: return
        runCatching { window.history.replaceState(null, "", window.location.pathname + window.location.search) }
    }

    fun takePendingCode(): String? = pending.also { pending = null }

    /** The room strip's Copy invitation / Copy code buttons, with a line saying whether it worked. */
    fun actions(roomCode: String?): HTMLElement? {
        if (roomCode == null || !code.matches(roomCode)) return null
        val box = MultiplayerScreen.panel("osada-mp-invite")
        val feedback = MultiplayerScreen.text("").apply { className = "osada-mp-invite-feedback" }
        feedback.setAttribute("role", "status")
        val base = window.location.origin + window.location.pathname + window.location.search
        box.appendChild(copyButton("mpCopyInvite", "multiplayer.invite.copy_link", link(base, roomCode), feedback))
        box.appendChild(copyButton("mpCopyCode", "multiplayer.invite.copy_code", roomCode, feedback))
        box.appendChild(feedback)
        return box
    }

    private fun copyButton(
        id: String,
        labelKey: String,
        value: String,
        feedback: HTMLElement,
    ): HTMLButtonElement {
        val button = MultiplayerScreen.button(I18n.t(labelKey), quiet = true)
        button.id = id
        button.onclick = {
            copy(value) { copied ->
                feedback.textContent =
                    if (copied) {
                        I18n.t("multiplayer.invite.copied")
                    } else {
                        I18n.t("multiplayer.invite.copy_failed", mapOf("text" to value))
                    }
                window.setTimeout({ if (feedback.isConnected) feedback.textContent = "" }, FEEDBACK_MILLIS)
            }
        }
        return button
    }

    /** The asynchronous clipboard where the browser offers it; refused or absent reports false. */
    private fun copy(
        text: String,
        done: (Boolean) -> Unit,
    ) {
        val clipboard = window.navigator.asDynamic().clipboard
        if (clipboard == null || clipboard == undefined) {
            done(false)
            return
        }
        runCatching {
            clipboard
                .writeText(text)
                .then({ _: dynamic -> done(true) }, { _: dynamic -> done(false) })
        }.onFailure { done(false) }
    }
}
