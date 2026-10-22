package org.osada.multiplayer.command

import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.model.Player
import org.osada.model.getUnitById
import org.osada.model.isInitialDeploymentWindow
import org.osada.model.landInHangar
import org.osada.rules.CarrierHangars
import org.osada.rules.HangarStowage
import org.osada.rules.UnitActionAvailability
import org.osada.rules.UnitActionContext
import org.osada.rules.UnitActionId

/**
 * The host's half of the hangar orders: the same predicates the client's chips, window and
 * deployment click read, then the same model calls. The window is local UI and never travels.
 *
 * The SUBJECT is the unit the room's gates check (owner, co-op command, "whoever acts on it
 * commands it"): the formation landing or being stowed, and the CONTAINER for a launch -- the
 * single-player rule is that only the container's owner launches (`HangarDialog.launchBlock`), and
 * `CarrierHangars.launch` hands the passenger to that owner. The passenger keeps its id either way.
 */
internal object HangarCommandRules {
    fun legal(
        map: GameMap,
        command: HangarOrder,
        subject: GameUnit?,
    ): Boolean {
        val player = map.currentPlayer
        if (player == null || subject == null || subject.destroyed) return false
        return when (command) {
            is LandInHangar -> landingLegal(map, player, subject, map.getUnitById(command.containerId))
            is LaunchFromHangar -> launchLegal(map, player, subject, command)
            is StowInHangar ->
                map.getUnitById(command.containerId)?.let { container ->
                    player.getCoreUnitList().any { it === subject } &&
                        HangarStowage.canStowAtDeployment(subject, container, player.side)
                } == true
            is ReturnFromHangarToReserve ->
                subject.containedIn?.owner == player.id &&
                    map.isInitialDeploymentWindow(player) &&
                    player.getCoreUnitList().any { it === subject }
        }
    }

    /** The Land chip's answer, or Take cover's, for exactly the container the chip would use. */
    private fun landingLegal(
        map: GameMap,
        player: Player,
        unit: GameUnit,
        container: GameUnit?,
    ): Boolean {
        if (container == null) return false
        val context = UnitActionContext(map, unit, player)
        val lands =
            HangarStowage.landingContainer(map, unit) === container &&
                UnitActionAvailability.forAction(UnitActionId.LAND_IN_HANGAR, context).enabled
        val covers =
            HangarStowage.coverContainer(map, unit) === container &&
                UnitActionAvailability.forAction(UnitActionId.ENTER_COVER, context).enabled
        return lands || covers
    }

    /** The hangar window's own rule (`HangarDialog.launchBlock`) and an offered take-off hex. */
    private fun launchLegal(
        map: GameMap,
        player: Player,
        container: GameUnit,
        command: LaunchFromHangar,
    ): Boolean {
        val passenger = container.hangar.firstOrNull { it.id == command.passengerId }
        val hex = map.map?.getOrNull(command.hex.y)?.getOrNull(command.hex.x)
        return passenger != null &&
            hex != null &&
            container.owner == player.id &&
            !map.isInitialDeploymentWindow(player) &&
            hex in CarrierHangars.launchCells(map, passenger, container)
    }

    /**
     * Applies an order [legal] accepted. A launch goes through `CarrierHangars.launch`, not
     * `GameMap.launchFromHangar`: the latter also selects the passenger and draws its range, which
     * is the launching player's screen, not the host's.
     */
    fun apply(
        map: GameMap,
        command: HangarOrder,
        subject: GameUnit,
    ) {
        val applied =
            when (command) {
                is LandInHangar -> map.landInHangar(subject, requireNotNull(map.getUnitById(command.containerId)))
                is LaunchFromHangar -> {
                    val passenger = subject.hangar.first { it.id == command.passengerId }
                    val hex = map.map?.getOrNull(command.hex.y)?.getOrNull(command.hex.x)
                    CarrierHangars.launch(map, passenger, subject, requireNotNull(hex))
                }
                is StowInHangar ->
                    HangarStowage.stowAtDeployment(map, subject, requireNotNull(map.getUnitById(command.containerId)))
                is ReturnFromHangarToReserve -> HangarStowage.returnToReserve(subject)
            }
        check(applied) { "Hangar order was not applied" }
    }
}

/** The unit a hangar order's gates check; see [HangarCommandRules]. */
internal fun HangarOrder.subjectUnitId(): Int =
    when (this) {
        is LandInHangar -> unitId
        is LaunchFromHangar -> containerId
        is StowInHangar -> reserveUnitId
        is ReturnFromHangarToReserve -> unitId
    }
