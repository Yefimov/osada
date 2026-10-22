package org.osada.multiplayer

import org.osada.multiplayer.ui.LobbyBlockers
import org.osada.multiplayer.ui.LobbyBlockers.Seat
import org.osada.multiplayer.ui.RoomInvitation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The lobby says what it is waiting for (UX-4), and an invitation carries only the code (UX-3). */
class LobbyClarityTest {
    private val ready = Seat("Anna", ready = true, connected = true)

    @Test
    fun startNamesTheFirstThingMissingInOrder() {
        assertEquals("multiplayer.blocker.choose_battle", LobbyBlockers.start(listOf(ready), 2, 4, false)?.first)
        assertEquals(
            "multiplayer.blocker.need_players" to mapOf<String, Any>("count" to 1, "min" to 2),
            LobbyBlockers.start(listOf(ready), 2, 4, true),
        )
        val away = Seat("Boris", ready = true, connected = false)
        assertEquals(
            "multiplayer.blocker.disconnected" to mapOf<String, Any>("names" to "Boris"),
            LobbyBlockers.start(listOf(ready, away), 2, 4, true),
        )
        val waiting = Seat("Vera", ready = false, connected = true)
        val bare = Seat("Gleb", ready = true, connected = true, hasCommander = false)
        assertEquals(
            "multiplayer.blocker.no_commander",
            LobbyBlockers.start(listOf(ready, waiting, bare), 2, 4, true)?.first,
            "a missing commander comes before readiness: Ready needs one",
        )
        assertEquals(
            "multiplayer.blocker.not_ready" to mapOf<String, Any>("names" to "Vera"),
            LobbyBlockers.start(listOf(ready, waiting), 2, 4, true),
        )
        assertNull(LobbyBlockers.start(listOf(ready, ready.copy(name = "Dmitri")), 2, 4, true))
    }

    @Test
    fun readyExplainsSetupIssuesBeforeTheBattleChoice() {
        assertEquals("Too many abilities.", LobbyBlockers.ready(listOf("Too many abilities."), false, false))
        assertNull(LobbyBlockers.ready(emptyList(), true, false))
    }

    @Test
    fun anInvitationCarriesTheRoomCodeAndNothingElse() {
        val link = RoomInvitation.link("https://osada.fun/?mpEndpoint=wss://x#old", "AB2C3D")
        assertEquals("https://osada.fun/?mpEndpoint=wss://x#osada-join=AB2C3D", link)
        assertEquals("AB2C3D", RoomInvitation.parse("#osada-join=ab2c3d"))
        assertNull(RoomInvitation.parse("#osada-join=AB2C3D&token=secret"), "anything but a code is refused")
        assertNull(RoomInvitation.parse("#osada-account=xyz"))
        assertFalse(link.contains("token"))
        assertTrue(link.endsWith("AB2C3D"))
    }
}
