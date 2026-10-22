@file:Suppress("TooManyFunctions")

package org.osada.multiplayer.ui

import kotlinx.browser.document
import org.osada.i18n.I18n
import org.osada.multiplayer.coop.CoopCheckpoint
import org.osada.ui.RulesWindow
import org.osada.ui.RulesetSelection
import org.osada.ui.makeHidden
import org.osada.ui.makeVisible
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLDivElement
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLOptionElement
import org.w3c.dom.HTMLSelectElement

/** A seat as the lobby renders it — no transport or game types leak into the DOM layer. */
data class LobbyRow(
    val displayName: String,
    val isHost: Boolean,
    val ready: Boolean,
    val connected: Boolean,
)

class HubModel(
    val displayName: String,
    val onlineAvailable: Boolean,
    val backendLabel: String,
    val onCreate: (displayName: String) -> Unit,
    val onCreateCoop: (displayName: String) -> Unit,
    val onJoin: (roomCode: String, displayName: String) -> Unit,
    val onBack: () -> Unit,
    val onRestore: (String, CoopCheckpoint) -> Unit,
)

/** One row of the scenario picker; [group] is the campaign the scenario belongs to. */
data class ScenarioChoice(
    val file: String,
    val name: String,
    val group: String,
)

class LobbyModel(
    val roomCode: String?,
    val message: String?,
    val rows: List<LobbyRow>,
    val maxParticipants: Int,
    val selfReady: Boolean,
    val readyEnabled: Boolean,
    val isHost: Boolean,
    val scenarios: List<ScenarioChoice>,
    val selectedScenarioFile: String?,
    val selectedScenarioName: String?,
    val startEnabled: Boolean,
    val onScenarioSelected: (String) -> Unit,
    val onToggleReady: () -> Unit,
    val onStart: () -> Unit,
    val onLeave: () -> Unit,
    val sides: List<MultiplayerSideChoice> = emptyList(),
    val selectedPlayerId: Int = 0,
    val onSideSelected: (Int) -> Unit = {},
    /** Why Start cannot be pressed yet ([LobbyBlockers]); null when nothing is missing. */
    val startBlocker: String? = null,
    /** Why this player's Ready is disabled; null when it is not. */
    val readyBlocker: String? = null,
)

/** The room link as the header pill says it (UX-5); never a decoration that implies a healthy link. */
enum class LinkStatus {
    IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    CLOSED,
    UNAVAILABLE,
}

/**
 * All DOM for the multiplayer screens.
 *
 * The root keeps the id `smMultiplayerLocal` because the whole `.osada-mp-*` block in
 * `osada-theme.css` is anchored on it; the screen itself is no longer local-only.
 */
object MultiplayerScreen {
    private const val ROOT_ID = "smMultiplayerLocal"
    private const val STATUS_ID = "multiplayerNetworkStatus"
    private const val ROOM_CODE_LENGTH = 6
    private const val LINK_ID = "osadaMpLink"

    /** The transport's state, read whenever a header is drawn; set by the multiplayer client. */
    var linkStatus: () -> LinkStatus = { LinkStatus.IDLE }

    fun showHub(model: HubModel) {
        makeHidden("smMain")
        makeVisible("startmenu")
        val root = ensureRoot()
        root.innerHTML = ""
        appendHeader(
            root,
            I18n.t("multiplayer.online.eyebrow"),
            I18n.t("multiplayer.title"),
            I18n.t("multiplayer.online.description"),
        )

        val body = panel("osada-mp-body")
        root.appendChild(body)

        val nameInput = input(I18n.t("multiplayer.display_name.label"), model.displayName)
        nameInput.id = "mpLocalName"
        val identity = panel("osada-mp-card osada-mp-identity")
        identity.appendChild(cardHeading(I18n.t("multiplayer.identity.title"), I18n.t("multiplayer.identity.help")))
        identity.appendChild(field(I18n.t("multiplayer.display_name.label"), nameInput))
        body.appendChild(identity)

        if (!model.onlineAvailable) body.appendChild(offlineNotice())

        val choices = panel("osada-mp-choices")
        body.appendChild(choices)
        // UX-1: two actions, Host and Join; the mode is chosen inside Host. Resume follows them.
        choices.appendChild(hostCard(model, nameInput))
        choices.appendChild(joinCard(model, nameInput))
        CoopRecoveryScreen.appendPicker(body, { nameInput.value }, model.onlineAvailable, model.onRestore)

        val footer = panel("osada-mp-footer")
        footer.appendChild(
            text(I18n.t("multiplayer.online.same_build.help")).apply { className = "osada-mp-footnote" },
        )
        val back = button(I18n.t("multiplayer.back.label"), quiet = true)
        back.onclick = { model.onBack() }
        footer.appendChild(back)
        root.appendChild(footer)
    }

    fun showLobby(model: LobbyModel) {
        val root = ensureRoot()
        root.innerHTML = ""
        appendHeader(
            root,
            I18n.t("multiplayer.online.eyebrow"),
            I18n.t("multiplayer.lobby.title"),
            I18n.t("multiplayer.lobby.description"),
            compact = true,
        )

        val body = panel("osada-mp-body osada-mp-body--lobby")
        root.appendChild(body)
        body.appendChild(roomStrip(model))
        model.message?.let {
            body.appendChild(text(it).apply { className = "osada-mp-alert osada-mp-alert--info" })
        }
        body.appendChild(scenarioCard(model))
        body.appendChild(rosterCard(model))
        root.appendChild(lobbyFooter(model))
    }

    fun showError(value: String) {
        val root = ensureRoot()
        root.querySelector(".osada-mp-alert--error")?.remove()
        root.querySelector(".osada-mp-body")?.appendChild(
            text(value).apply { className = "osada-mp-alert osada-mp-alert--error" },
        )
    }

    fun hide() {
        ensureRoot().style.display = "none"
        makeHidden("startmenu")
    }

    fun closeToMainMenu() {
        ensureRoot().style.display = "none"
        makeVisible("smMain")
        makeVisible("startmenu")
    }

    fun installStatusBadge(text: String) {
        val existing = document.getElementById(STATUS_ID) as? HTMLDivElement
        val status =
            existing ?: (document.createElement("div") as HTMLDivElement).also {
                it.id = STATUS_ID
                it.style.position = "fixed"
                it.style.top = "6px"
                it.style.right = "12px"
                it.style.zIndex = "200"
                it.style.padding = "5px 10px"
                it.style.background = "rgba(0,0,0,.78)"
                it.style.color = "#9fe3a9"
                document.body?.appendChild(it)
            }
        status.textContent = text
        status.style.display = if (text.isEmpty()) "none" else ""
    }

    fun statusText(): String = (document.getElementById(STATUS_ID) as? HTMLDivElement)?.textContent.orEmpty()

    fun setStatus(value: String) {
        (document.getElementById(STATUS_ID) as? HTMLDivElement)?.let {
            it.textContent = value
            it.style.display = if (value.isEmpty()) "none" else ""
        }
    }

    /** Shown when the page was not served over HTTP, where no socket can be opened at all. */
    private fun offlineNotice(): HTMLDivElement =
        panel("osada-mp-alert osada-mp-alert--error").apply {
            textContent = I18n.t("multiplayer.online.unavailable")
        }

    /**
     * Hosting, with the room's mode chosen inside it: the 2-4 player cooperative commanders
     * (`docs/multiplayer/cooperative-commanders.md`) first, then the ordinary two-player room.
     */
    private fun hostCard(
        model: HubModel,
        nameInput: HTMLInputElement,
    ): HTMLDivElement {
        val card = panel("osada-mp-card osada-mp-action-card osada-mp-action-card--host")
        card.appendChild(stepBadge("01", I18n.t("multiplayer.host.label")))
        card.appendChild(cardHeading(I18n.t("multiplayer.host.title"), I18n.t("multiplayer.host.help")))
        card.appendChild(
            modeOption(
                "osada-mp-mode--coop",
                "multiplayer.coop.create",
                model.onlineAvailable,
            ) { model.onCreateCoop(nameInput.value) },
        )
        card.appendChild(
            modeOption("osada-mp-mode--shared", "multiplayer.create", model.onlineAvailable) {
                model.onCreate(nameInput.value)
            },
        )
        return card
    }

    /** One way to host: its title with the player count, what it is, and the button that opens it. */
    private fun modeOption(
        modeClass: String,
        keyPrefix: String,
        enabled: Boolean,
        onCreate: () -> Unit,
    ): HTMLDivElement {
        val option = panel("osada-mp-mode $modeClass")
        option.appendChild(text(I18n.t("$keyPrefix.title")).apply { className = "osada-mp-mode-title" })
        option.appendChild(text(I18n.t("$keyPrefix.help")).apply { className = "osada-mp-mode-help" })
        val create = button(I18n.t("$keyPrefix.label"), primary = true)
        create.disabled = !enabled
        create.onclick = { onCreate() }
        option.appendChild(create)
        return option
    }

    private fun joinCard(
        model: HubModel,
        nameInput: HTMLInputElement,
    ): HTMLDivElement {
        val codeInput = input(I18n.t("multiplayer.room_code.label"), RoomInvitation.takePendingCode().orEmpty())
        codeInput.id = "mpLocalCode"
        codeInput.maxLength = ROOM_CODE_LENGTH
        codeInput.classList.add("osada-mp-input--code")
        val card = panel("osada-mp-card osada-mp-action-card osada-mp-action-card--join")
        card.appendChild(stepBadge("02", I18n.t("multiplayer.join_step.label")))
        card.appendChild(cardHeading(I18n.t("multiplayer.join.title"), I18n.t("multiplayer.join.help")))
        card.appendChild(field(I18n.t("multiplayer.room_code.label"), codeInput))
        val join = button(I18n.t("multiplayer.join.label"))
        join.disabled = !model.onlineAvailable
        join.onclick = { model.onJoin(codeInput.value, nameInput.value) }
        card.appendChild(join)
        return card
    }

    private fun roomStrip(model: LobbyModel): HTMLDivElement {
        val room = panel("osada-mp-room-strip")
        room.appendChild(
            text(I18n.t("multiplayer.room_code.label").uppercase()).apply { className = "osada-mp-room-label" },
        )
        room.appendChild(text(model.roomCode ?: "—").apply { className = "osada-mp-room-code" })
        room.appendChild(
            text(I18n.t("multiplayer.online.room_code.help")).apply { className = "osada-mp-room-help" },
        )
        RoomInvitation.actions(model.roomCode)?.let(room::appendChild)
        return room
    }

    /**
     * Which battle the room will play. Only the host can change it; the guest sees the same line
     * read-only, because the server clears everyone's readiness whenever the choice changes.
     */
    private fun scenarioCard(model: LobbyModel): HTMLDivElement {
        val card = panel("osada-mp-card osada-mp-scenario-card")
        card.appendChild(
            cardHeading(
                I18n.t("multiplayer.scenario.title"),
                if (model.isHost) {
                    I18n.t("multiplayer.scenario.help.host")
                } else {
                    I18n.t("multiplayer.scenario.help.guest")
                },
            ),
        )
        if (model.isHost) {
            card.appendChild(scenarioSelect(model))
        } else {
            card.appendChild(
                text(model.selectedScenarioName ?: I18n.t("multiplayer.scenario.waiting"))
                    .apply { className = "osada-mp-scenario-name" },
            )
        }
        // The host owns the room's rules; a guest gets the same window read-only
        // (`docs/design/ruleset-profiles.md` §§5, 6).
        RulesWindow.installButton(card, RulesetSelection.Surface.MULTIPLAYER, readOnlyWindow = !model.isHost)
        card.appendChild(sideSelect(model.sides, model.selectedPlayerId, model.isHost, model.onSideSelected))
        return card
    }

    internal fun sideSelect(
        sides: List<MultiplayerSideChoice>,
        selectedPlayerId: Int,
        editable: Boolean,
        onSelected: (Int) -> Unit,
    ): HTMLElement {
        val select = document.createElement("select") as HTMLSelectElement
        select.id = "mpSideSelect"
        select.className = "osada-mp-input"
        select.disabled = !editable || sides.isEmpty()
        sides.forEach { side ->
            val option = document.createElement("option") as HTMLOptionElement
            option.value = side.playerId.toString()
            option.textContent = side.label
            option.selected = side.playerId == selectedPlayerId
            select.appendChild(option)
        }
        select.onchange = { select.value.toIntOrNull()?.let(onSelected) }
        return field(I18n.t("multiplayer.side.label"), select)
    }

    private fun scenarioSelect(model: LobbyModel): HTMLElement =
        scenarioSelect(model.scenarios, model.selectedScenarioFile, model.onScenarioSelected)

    /** The campaign-grouped battle picker; shared with the cooperative lobby. */
    internal fun scenarioSelect(
        scenarios: List<ScenarioChoice>,
        selectedScenarioFile: String?,
        onScenarioSelected: (String) -> Unit,
    ): HTMLElement {
        val select = document.createElement("select") as HTMLSelectElement
        select.className = "osada-mp-input osada-mp-scenario-select"
        if (selectedScenarioFile == null) {
            val placeholder = document.createElement("option") as HTMLOptionElement
            placeholder.value = ""
            placeholder.textContent = I18n.t("multiplayer.scenario.choose")
            select.appendChild(placeholder)
        }
        // Campaigns become <optgroup>s, which is exactly the folded-by-campaign reading the
        // scenario register gives — for free, and with the browser's own keyboard search.
        var group: HTMLElement? = null
        var groupName = ""
        scenarios.forEach { choice ->
            if (choice.group != groupName || group == null) {
                groupName = choice.group
                group =
                    (document.createElement("optgroup") as HTMLElement).also {
                        it.setAttribute("label", groupName)
                        select.appendChild(it)
                    }
            }
            val option = document.createElement("option") as HTMLOptionElement
            option.value = choice.file
            option.textContent = choice.name
            option.selected = choice.file == selectedScenarioFile
            group.appendChild(option)
        }
        select.onchange = {
            val value = select.value
            if (value.isNotEmpty()) onScenarioSelected(value)
        }
        return select
    }

    private fun rosterCard(model: LobbyModel): HTMLDivElement {
        val card = panel("osada-mp-card osada-mp-roster-card")
        card.appendChild(
            cardHeading(
                I18n.t("multiplayer.roster.title"),
                I18n.t(
                    "multiplayer.roster.count",
                    mapOf("count" to model.rows.size, "max" to model.maxParticipants),
                ),
            ),
        )
        val roster = panel("osada-mp-roster")
        model.rows.forEachIndexed { index, row -> roster.appendChild(rosterRow(index, row)) }
        repeat((model.maxParticipants - model.rows.size).coerceAtLeast(0)) { offset ->
            val empty = panel("osada-mp-player osada-mp-player--empty")
            empty.appendChild(
                text((model.rows.size + offset + 1).toString()).apply { className = "osada-mp-player-index" },
            )
            empty.appendChild(
                text(I18n.t("multiplayer.participant.waiting")).apply { className = "osada-mp-player-name" },
            )
            roster.appendChild(empty)
        }
        card.appendChild(roster)
        return card
    }

    private fun rosterRow(
        index: Int,
        row: LobbyRow,
    ): HTMLDivElement {
        val player = panel("osada-mp-player")
        player.appendChild(text((index + 1).toString()).apply { className = "osada-mp-player-index" })
        val identity = panel("osada-mp-player-identity")
        identity.appendChild(text(row.displayName).apply { className = "osada-mp-player-name" })
        identity.appendChild(
            text(
                I18n.t(
                    if (row.isHost) "multiplayer.participant.host" else "multiplayer.participant.guest",
                ),
            ).apply { className = "osada-mp-player-role" },
        )
        player.appendChild(identity)
        val stateKey =
            when {
                !row.connected -> "multiplayer.connection.reconnecting"
                row.ready -> "multiplayer.participant.ready"
                else -> "multiplayer.participant.not_ready"
            }
        player.appendChild(
            text(I18n.t(stateKey).uppercase()).apply {
                className =
                    if (row.ready && row.connected) {
                        "osada-mp-ready-state osada-mp-ready-state--ready"
                    } else {
                        "osada-mp-ready-state"
                    }
            },
        )
        return player
    }

    private fun lobbyFooter(model: LobbyModel): HTMLDivElement {
        val footer = panel("osada-mp-footer")
        blockerLine(model.startBlocker, model.readyBlocker)?.let(footer::appendChild)
        val ready =
            button(
                I18n.t(if (model.selfReady) "multiplayer.ready.cancel.label" else "multiplayer.ready.label"),
            )
        ready.disabled = !model.readyEnabled
        ready.onclick = { model.onToggleReady() }
        footer.appendChild(ready)
        if (model.isHost) {
            val start = button(I18n.t("multiplayer.start.label"), primary = true)
            start.disabled = !model.startEnabled
            start.onclick = { model.onStart() }
            footer.appendChild(start)
        }
        val leave = button(I18n.t("multiplayer.leave.label"), quiet = true)
        leave.onclick = { model.onLeave() }
        footer.appendChild(leave)
        return footer
    }

    internal fun ensureRoot(): HTMLDivElement {
        val existing = document.getElementById(ROOT_ID) as? HTMLDivElement
        if (existing != null) {
            existing.className = "mainPanel osada-mp-screen"
            existing.removeAttribute("style")
            existing.style.display = "flex"
            return existing
        }
        val root = document.createElement("div") as HTMLDivElement
        root.id = ROOT_ID
        root.className = "mainPanel osada-mp-screen"
        document.getElementById("startmenu")?.appendChild(root)
        return root
    }

    /** [compact] is the lobbies' shorter header (UX-2), which leaves the first screenful to the room. */
    internal fun appendHeader(
        root: HTMLDivElement,
        eyebrow: String,
        heading: String,
        description: String,
        compact: Boolean = false,
    ) {
        val header = panel("osada-mp-header" + if (compact) " osada-mp-header--compact" else "")
        val copy = panel("osada-mp-header-copy")
        copy.appendChild(text(eyebrow).apply { className = "osada-mp-eyebrow" })
        copy.appendChild(
            document.createElement("h2").apply {
                className = "osada-mp-title"
                textContent = heading
            },
        )
        copy.appendChild(text(description).apply { className = "osada-mp-subtitle" })
        header.appendChild(copy)
        header.appendChild(panel("osada-mp-link").apply { id = LINK_ID })
        root.appendChild(header)
        refreshLinkStatus()
    }

    /** Repaints the header pill from [linkStatus]; text accompanies the colour. */
    fun refreshLinkStatus() {
        val pill = document.getElementById(LINK_ID) as? HTMLElement ?: return
        val status = linkStatus()
        val name = status.name.lowercase()
        pill.className = "osada-mp-link osada-mp-link--$name"
        pill.setAttribute("role", "status")
        pill.innerHTML = ""
        pill.appendChild(panel("osada-mp-link-dot").apply { setAttribute("aria-hidden", "true") })
        pill.appendChild(text(I18n.t("multiplayer.link.state.$name")).apply { className = "osada-mp-link-label" })
    }

    /**
     * The sentence beside the footer's buttons: what this player's Ready needs first, otherwise
     * what the room's Start is waiting for -- shown to guests too, so nobody wonders why the match
     * does not begin. Start itself stays the host's.
     */
    internal fun blockerLine(
        startBlocker: String?,
        readyBlocker: String?,
    ): HTMLDivElement? {
        val line = readyBlocker ?: startBlocker ?: return null
        return text(line).apply {
            className = "osada-mp-blocker"
            setAttribute("role", "status")
        }
    }

    internal fun text(value: String) = (document.createElement("div") as HTMLDivElement).apply { textContent = value }

    internal fun panel(className: String) =
        (document.createElement("div") as HTMLDivElement).apply { this.className = className }

    internal fun cardHeading(
        heading: String,
        description: String,
    ): HTMLDivElement =
        panel("osada-mp-card-heading").apply {
            appendChild(text(heading).apply { className = "osada-mp-card-title" })
            appendChild(text(description).apply { className = "osada-mp-card-copy" })
        }

    internal fun stepBadge(
        number: String,
        label: String,
    ): HTMLDivElement =
        panel("osada-mp-step").apply {
            appendChild(text(number).apply { className = "osada-mp-step-number" })
            appendChild(text(label).apply { className = "osada-mp-step-label" })
        }

    internal fun field(
        label: String,
        control: HTMLElement,
    ): HTMLDivElement =
        panel("osada-mp-field").apply {
            appendChild(text(label).apply { className = "osada-mp-field-label" })
            appendChild(control)
        }

    internal fun button(
        value: String,
        primary: Boolean = false,
        quiet: Boolean = false,
    ) = (document.createElement("button") as HTMLButtonElement).apply {
        type = "button"
        textContent = value
        className =
            when {
                primary -> "osada-mp-button osada-mp-button--primary"
                quiet -> "osada-mp-button osada-mp-button--quiet"
                else -> "osada-mp-button"
            }
    }

    internal fun input(
        placeholder: String,
        value: String,
    ) = (document.createElement("input") as HTMLInputElement).apply {
        this.placeholder = placeholder
        this.value = value
        type = "text"
        className = "osada-mp-input"
    }
}
