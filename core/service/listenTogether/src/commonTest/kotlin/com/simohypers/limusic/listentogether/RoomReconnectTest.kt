package com.simohypers.limusic.listentogether

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class RoomReconnectTest {
    private val host = ListenTogetherState(
        roomCode = "ABCD1234",
        connection = ConnectionState.Connecting,
        inPerson = true,
        isHost = true,
        guestControl = true,
    )

    @Test
    fun openingSocketDoesNotValidateAnOldInvitation() {
        val opened = ListenTogetherEvent.Connected("", resumed = true)
        assertFalse(host.socketOpened(opened).isConnected)
        val confirmed = host.copy(connection = ConnectionState.Connected(""))
        assertEquals(confirmed, confirmed.socketOpened(opened))
    }

    @Test
    fun expiryDropsEveryRoomFieldAndKeepsSocketUsable() {
        val expired = host.serverError(ErrorPayload("session_expired", "Your session has expired."))
        assertEquals(ListenTogetherState(connection = ConnectionState.Connected(""), error = "session_expired"), expired)
        assertFalse(expired.inRoom)
        assertTrue(expired.isConnected)
    }

    @Test
    fun missingRoomEndsThePendingJoin() {
        val waiting = ListenTogetherState(pendingJoinCode = "ABCD1234")
        assertEquals(ListenTogetherState(error = "room_not_found"), waiting.serverError(ErrorPayload("room_not_found")))
    }
}
