package com.simohypers.limusic.data.listentogether

import com.simohypers.limusic.domain.data.model.listentogether.RoomConnection
import com.simohypers.limusic.domain.data.model.listentogether.RoomInvite
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.InPersonHost
import com.simohypers.limusic.domain.repository.ListenTogetherRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

class InPersonHostImpl(
    private val repository: ListenTogetherRepository,
    private val dataStore: DataStoreManager,
    private val bridge: ListenTogetherPlaybackBridge,
) : InPersonHost {
    private val opening = Mutex()

    override suspend fun open(): String? = opening.withLock {
        bridge.start()
        val room = repository.room
        val initial = room.value
        if (initial.pendingJoinCode != null) return null
        if (!initial.inRoom) {
            if (initial.connection is RoomConnection.Connecting) return null
            repository.clearError()
            val name = dataStore.getString(ListenTogetherPrefs.NAME).first().orEmpty().ifBlank { "Android Auto" }
            if (!room.value.isConnected) {
                repository.connect()
                val connected = withTimeoutOrNull(15_000) {
                    room.first { it.isConnected || it.connection is RoomConnection.Failed }
                }
                if (connected?.isConnected != true) return null
            }
            if (room.value.pendingJoinCode != null || room.value.inRoom) return null
            repository.createRoom(name, inPerson = true)
            withTimeoutOrNull(15_000) {
                room.first { it.inRoom || it.error != null || !it.isConnected }
            } ?: return null
        }
        val active = room.value
        if (!active.isHost || !active.inPerson || !active.isConnected) return null
        val server = dataStore.getString(ListenTogetherPrefs.SERVER_URL).first().orEmpty()
        RoomInvite.makeLink(server, active.inviteCode)
    }
}
