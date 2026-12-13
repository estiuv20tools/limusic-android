package com.simohypers.limusic.listentogether

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class InPersonRoomTest {
    @Test
    fun remoteNamesStayUnmarkedAndControllersRoundTrip() {
        val name = "María 🎵"
        assertEquals(name, InPersonRoom.participant(name, false))
        assertFalse(InPersonRoom.compatible(name))
        val reserved = "[LT-P1] User"
        val escaped = InPersonRoom.participant(reserved, false)
        assertFalse(InPersonRoom.compatible(escaped))
        assertEquals(reserved, InPersonRoom.displayName(escaped))
        val controller = InPersonRoom.participant(name, true)
        assertTrue(InPersonRoom.compatible(controller))
        assertEquals(name, InPersonRoom.displayName(controller))
    }

    @Test
    fun theHostMustConfirmTheModeEvenWhenAGuestHasTheMarker() {
        val guest = UserInfo(username = InPersonRoom.participant("Guest", true))
        val remote = UserInfo(username = "Owner", isHost = true)
        assertFalse(InPersonRoom.hasCompatibleHost(null))
        assertFalse(InPersonRoom.hasCompatibleHost(RoomState(users = listOf(guest, remote))))
        val owner = remote.copy(username = InPersonRoom.participant("Owner", true))
        assertTrue(InPersonRoom.hasCompatibleHost(RoomState(users = listOf(guest, owner))))
    }
}
