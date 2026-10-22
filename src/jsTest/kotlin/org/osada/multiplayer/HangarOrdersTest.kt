package org.osada.multiplayer

import org.osada.GameHolder
import org.osada.MovMethod
import org.osada.UnitClass
import org.osada.UnitType
import org.osada.model.EfileConfig
import org.osada.model.Equipment
import org.osada.model.EquipmentData
import org.osada.model.GameMap
import org.osada.model.GameUnit
import org.osada.multiplayer.command.CommandValidation
import org.osada.multiplayer.command.GameCommand
import org.osada.multiplayer.command.GameCommandJson
import org.osada.multiplayer.command.HexCoordinate
import org.osada.multiplayer.command.LandInHangar
import org.osada.multiplayer.command.LaunchFromHangar
import org.osada.multiplayer.command.MoveUnit
import org.osada.multiplayer.command.OsadaGameCommandApplier
import org.osada.multiplayer.command.OsadaGameCommandValidator
import org.osada.multiplayer.command.ReturnFromHangarToReserve
import org.osada.multiplayer.command.StowInHangar
import org.osada.multiplayer.command.findCommandUnit
import org.osada.multiplayer.command.toPayloadJson
import org.osada.rules.OgRulesTestHarness
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The hangar in a room (2026-10-21): the window is local, the four orders travel, and the host
 * checks each against the predicates the client's chips read (`HangarCommandRules`).
 */
class HangarOrdersTest : OgRulesTestHarness() {
    private val airbaseEqid = 465
    private val planeEqid = 997

    @BeforeTest
    fun setup() {
        installTestWorld()
        EfileConfig.setForTest(emptyMap())
        Equipment.putEquipment(
            airbaseEqid,
            EquipmentData().apply {
                eqid = airbaseEqid
                name = "Airbase"
                uclass = UnitClass.FORTIFICATION.value
                target = UnitType.HARD.value
                hangarCap = 2
            },
        )
        Equipment.putEquipment(
            planeEqid,
            EquipmentData().apply {
                eqid = planeEqid
                name = "Fighter"
                uclass = UnitClass.FIGHTER.value
                target = UnitType.AIR.value
                movmethod = MovMethod.AIR.value
                movpoints = 8
                ammo = 6
                fuel = 40
            },
        )
    }

    @AfterTest
    fun teardown() = clearTestWorld()

    private fun liveWorld(turn: Int): GameMap {
        val map = world()
        map.turn = turn
        GameHolder.instance = holderFor(map)
        return map
    }

    private fun host(map: GameMap): Pair<OsadaGameCommandValidator, OsadaGameCommandApplier> {
        val game = GameHolder.instance ?: holderFor(map)
        return OsadaGameCommandValidator { game } to OsadaGameCommandApplier(gameProvider = { game })
    }

    private fun accepted(
        map: GameMap,
        command: GameCommand,
    ): Boolean = host(map).first.validate(command, null) == CommandValidation.Accepted

    @Test
    fun theHangarOrdersSurviveTheWire() {
        listOf(
            LandInHangar(7, 8, 0),
            LaunchFromHangar(8, 7, HexCoordinate(3, 4), 0),
            StowInHangar(9, 8, 0),
            ReturnFromHangarToReserve(9, 0),
        ).forEach { command -> assertEquals(command, GameCommandJson.decode(command.toPayloadJson())) }
    }

    @Test
    fun theHostLandsAnAircraftAndLaunchesItNextTurnUnderItsOwnId() {
        val map = liveWorld(turn = 3)
        val airbase = place(map, airbaseEqid, 3, 3, 0)
        val plane = place(map, planeEqid, 3, 4, 0)
        val (_, applier) = host(map)
        val idBefore = plane.id

        val land = LandInHangar(plane.id, airbase.id, friendly.id)
        assertTrue(accepted(map, land))
        applier.apply(land)
        assertSame(airbase, plane.containedIn)
        assertSame(plane, map.findCommandUnit(plane.id), "a passenger is still found, so co-op keeps its commander")

        val launch = LaunchFromHangar(airbase.id, plane.id, HexCoordinate(3, 3), friendly.id)
        assertFalse(accepted(map, launch), "not on the turn it landed")
        assertFalse(
            accepted(map, MoveUnit(plane.id, HexCoordinate(4, 3), HexCoordinate(5, 3), emptyList(), friendly.id)),
            "a unit inside a container cannot be ordered to move",
        )

        map.turn = 4
        assertTrue(accepted(map, launch))
        applier.apply(launch)
        assertNull(plane.containedIn)
        assertTrue(plane in map.units)
        assertEquals(idBefore, plane.id, "the passenger keeps the id it went in with")
    }

    @Test
    fun theHostRefusesAContainerTheClientWouldNotHaveOffered() {
        val map = liveWorld(turn = 3)
        val near = place(map, airbaseEqid, 3, 3, 0)
        val far = place(map, airbaseEqid, 6, 6, 0)
        val plane = place(map, planeEqid, 3, 4, 0)

        assertFalse(accepted(map, LandInHangar(plane.id, far.id, friendly.id)))
        assertTrue(accepted(map, LandInHangar(plane.id, near.id, friendly.id)))
        assertFalse(accepted(map, LandInHangar(plane.id, near.id, hostile.id)), "not the actor's aircraft")
    }

    @Test
    fun aReserveAircraftIsStowedAndReturnedDuringTheOpeningDeployment() {
        val map = liveWorld(turn = 1)
        val airbase = place(map, airbaseEqid, 3, 3, 0)
        val reserve =
            GameUnit(planeEqid).apply {
                id = 9001
                owner = friendly.id
                player = friendly
                isDeployed = false
            }
        friendly.setCoreUnitList(friendly.getCoreUnitList() + reserve)
        val (_, applier) = host(map)

        val stow = StowInHangar(reserve.id, airbase.id, friendly.id)
        assertTrue(accepted(map, stow))
        applier.apply(stow)
        assertSame(airbase, reserve.containedIn)
        assertFalse(accepted(map, stow), "already inside")

        val back = ReturnFromHangarToReserve(reserve.id, friendly.id)
        assertTrue(accepted(map, back))
        applier.apply(back)
        assertNull(reserve.containedIn)
        assertFalse(reserve.isDeployed)
        assertTrue(airbase.hangar.isEmpty())
    }

    @Test
    fun aStowedAircraftCannotGoBackToTheTrayOnceTheOpeningIsOver() {
        val map = liveWorld(turn = 1)
        val airbase = place(map, airbaseEqid, 3, 3, 0)
        val reserve =
            GameUnit(planeEqid).apply {
                id = 9002
                owner = friendly.id
                player = friendly
                isDeployed = false
            }
        friendly.setCoreUnitList(friendly.getCoreUnitList() + reserve)
        host(map).second.apply(StowInHangar(reserve.id, airbase.id, friendly.id))

        map.turn = 2
        assertFalse(accepted(map, ReturnFromHangarToReserve(reserve.id, friendly.id)))
    }
}
