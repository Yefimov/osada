package org.osada.multiplayer.ui

import org.osada.i18n.I18n
import org.osada.multiplayer.coop.CoopCheckpoint
import org.osada.multiplayer.persistence.CoopCheckpointStore
import org.osada.save.SaveStatus
import org.osada.ui.MessageDialogs
import org.osada.ui.addTag
import org.osada.ui.downloadJson
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.MouseEvent

/**
 * Co-op §14.9: the browser refused the network autosave (`osada-coop-checkpoint-v1`). The previous
 * disk checkpoint stays as it was; the newest acknowledged one is kept in memory and exported from
 * Headquarters, inside the match. Modelled on the single-player `MissionCheckpointNotice`: one
 * message when it happens, and a lasting export action rather than an automatic download.
 */
internal object CoopCheckpointNotice {
    fun show(reason: String) {
        MessageDialogs.messageDynamic(
            I18n.t("multiplayer.coop.checkpoint.memory_only.title"),
            I18n.t("multiplayer.coop.checkpoint.memory_only.body", mapOf("reason" to escapeHtml(describe(reason)))),
        )
    }

    /** The Headquarters roster's warning and export button; nothing while the checkpoint is on disk. */
    fun appendTo(body: HTMLElement) {
        if (!CoopCheckpointStore.heldInMemoryOnly) return
        val checkpoint = CoopCheckpointStore.latest() ?: return
        val alert = addTag(body, "div")
        alert.id = "coopCheckpointMemoryOnly"
        alert.className = "osada-hero-rosterrow-sub osada-coop-checkpoint-alert"
        alert.textContent =
            I18n.t(
                "multiplayer.coop.checkpoint.memory_only.roster",
                mapOf("reason" to describe(CoopCheckpointStore.failureReason ?: SaveStatus.SESSION_ONLY)),
            )
        val go = addTag(body, "button")
        go.id = "coopCheckpointExport"
        go.className = "osada-hero-locate"
        go.textContent = I18n.t("multiplayer.coop.checkpoint.export")
        go.onclick = { e: MouseEvent ->
            e.stopPropagation()
            export(checkpoint)
        }
    }

    fun export(checkpoint: CoopCheckpoint) {
        downloadJson(
            "osada-coop-${checkpoint.scenarioFile}-r${checkpoint.snapshot.revision}.json",
            JSON.parse<dynamic>(checkpoint.encode()),
        )
    }

    private fun describe(reason: String): String =
        if (reason == SaveStatus.SESSION_ONLY) {
            I18n.t("menu.main.restart_mission.not_saved.session_only")
        } else {
            reason
        }

    private fun escapeHtml(text: String): String =
        text
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
}
