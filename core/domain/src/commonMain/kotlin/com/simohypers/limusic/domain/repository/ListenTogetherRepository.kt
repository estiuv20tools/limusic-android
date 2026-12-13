package com.simohypers.limusic.domain.repository

import com.simohypers.limusic.domain.data.model.listentogether.LinkRemote
import com.simohypers.limusic.domain.data.model.listentogether.ListenTogetherRoom
import com.simohypers.limusic.domain.data.model.listentogether.RoomTrack
import kotlinx.coroutines.flow.StateFlow

/**
 * The app's view of a Listen Together room.
 *
 * The implementation owns the socket and the protocol; nothing above this interface knows either
 * exists, so the wire format (Limusic's server protocol) never reaches the ViewModels and screens.
 */
interface ListenTogetherRepository {
    val room: StateFlow<ListenTogetherRoom>

    fun connect()

    fun disconnect()

    fun createRoom(username: String, inPerson: Boolean = false)

    fun joinRoom(
        roomCode: String,
        username: String,
        inPerson: Boolean = false,
    )

    /** Gives up on a join that has not been answered. Local only. */
    fun cancelJoin()

    fun leaveRoom()

    fun approveJoin(userId: String)

    fun rejectJoin(userId: String)

    fun approveSuggestion(suggestionId: String)

    fun rejectSuggestion(suggestionId: String)

    fun kickUser(userId: String)

    fun transferHost(userId: String)

    /** A guest's adds, each sent to the host as its own suggestion, in order. */
    fun suggestTracks(tracks: List<RoomTrack>)

    /**
     * Guest, in a room whose host lets guests control it: sends [action] to the host, whose app runs
     * it for the room. False otherwise (also with no live socket), and nothing was sent.
     */
    fun guestControl(action: LinkRemote): Boolean

    /** Re-syncs a guest with the room after it has driven its own transport. */
    fun requestSync()

    fun currentPosition(): Long

    fun clearError()
}
