package com.simohypers.limusic.listentogether

import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext
import kotlin.time.TimeSource

private const val TAG = "ListenTogetherSession"

/** Where the socket is, independent of whether a room has been joined. */
sealed interface ConnectionState {
    data object Disconnected : ConnectionState

    data object Connecting : ConnectionState

    data class Connected(val serverVersion: String) : ConnectionState

    /** Retries are exhausted or the server refused us; the user has to act. */
    data class Failed(val reason: String) : ConnectionState
}

/** One person in the room, as the UI needs them. */
data class RoomMember(
    val userId: String,
    val username: String,
    val isHost: Boolean,
    val isConnected: Boolean,
)

data class PendingJoin(
    val userId: String,
    val username: String,
)

data class PendingSuggestion(
    val suggestionId: String,
    val fromUsername: String,
    val track: TrackInfo,
)

data class ListenTogetherState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    /** Null until a room is created or joined. */
    val roomCode: String? = null,
    val selfUserId: String = "",
    val isHost: Boolean = false,
    val inPerson: Boolean = false,
    val members: List<RoomMember> = emptyList(),
    val joinRequests: List<PendingJoin> = emptyList(),
    val suggestions: List<PendingSuggestion> = emptyList(),
    val currentTrack: TrackInfo? = null,
    val isPlaying: Boolean = false,
    val position: Long = 0L,
    /**
     * The room's queue, in the host's order.
     *
     * Without this a guest only ever knows the *current* track, so the moment it ends they carry
     * on with whatever their own player had queued — which is everyone listening to something
     * different one track later.
     */
    val queue: List<TrackInfo> = emptyList(),
    /** Server time the last transport command was captured at; 0 when unknown. */
    val lastActionServerTime: Long = 0L,
    /**
     * The code we asked to join and have not heard back about.
     *
     * Joining is not immediate — the host has to approve it — and without this the UI has nothing
     * to show between sending `join_room` and `join_approved` arriving, so a wrong code and a host
     * who simply has not looked at their phone are indistinguishable: both look like nothing
     * happened.
     */
    val pendingJoinCode: String? = null,
    /** Set once and cleared by the UI, so a transient failure cannot wedge the screen. */
    val error: String? = null,
    /** The host lets guests control playback: a guest's controls and queue edits go to the host. */
    val guestControl: Boolean = false,
    /** The host's shuffle and repeat ("off" | "all" | "one"; empty until the host says), for a guest's buttons. */
    val shuffle: Boolean = false,
    val repeat: String = "",
) {
    val inRoom: Boolean get() = roomCode != null
    val isConnected: Boolean get() = connection is ConnectionState.Connected
}

// A reopened socket must wait for the relay to confirm the seat before sharing the QR.
// The reply can also arrive before the socket event, so preserve a confirmed state.
internal fun ListenTogetherState.socketOpened(event: ListenTogetherEvent.Connected): ListenTogetherState =
    if (event.resumed && inRoom) this else copy(connection = ConnectionState.Connected(event.serverVersion))

internal fun ListenTogetherState.serverError(error: ErrorPayload): ListenTogetherState =
    when (error.code) {
        // The relay has discarded the token. The socket is still usable to create a fresh room.
        "session_expired" -> ListenTogetherState(connection = ConnectionState.Connected(""), error = error.code)
        "room_not_found" -> copy(pendingJoinCode = null, error = error.code)
        else -> copy(pendingJoinCode = null, error = error.message.ifBlank { error.code })
    }

/**
 * The room state machine.
 *
 * Consumes [ListenTogetherClient.events] and never touches a frame, which is what keeps it
 * testable without a socket and identical on Android and Desktop — the two platforms run entirely
 * separate player handlers, so anything that reached into playback from here would have to be
 * written twice.
 */
class ListenTogetherSession(
    private val client: ListenTogetherClient,
    dispatcher: CoroutineContext = Dispatchers.Default,
) : CoroutineScope {
    override val coroutineContext: CoroutineContext = SupervisorJob() + dispatcher

    private val _state = MutableStateFlow(ListenTogetherState())
    val state: StateFlow<ListenTogetherState> = _state.asStateFlow()

    /**
     * Host: answer every join request with an approval, no row to tap. A preference, so it sits
     * outside [state] and outlives every room. Done here rather than on the server so it works with
     * any server version, and a guest who becomes host goes by their own choice.
     */
    @Volatile
    private var autoAdmit = false

    private val _admitted = MutableSharedFlow<String>(extraBufferCapacity = 16)

    /** The name of each person let in by [setAutoAdmit]'s rule, once they are actually in. */
    val admitted: SharedFlow<String> = _admitted.asSharedFlow()

    /**
     * Host: let guests play, pause, skip, seek and edit the queue. A preference like [autoAdmit]:
     * each host announces it on taking the role, since the server drops it on a host change.
     */
    @Volatile
    private var allowGuests = false

    private val guestGate = GuestControlGate()
    private val clock = TimeSource.Monotonic.markNow()

    private val _guestControls = MutableSharedFlow<RemoteAction>(extraBufferCapacity = 16)

    /** Host: a guest's control that [GuestControlGate] let through, for the bridge to run as its own tap. */
    val guestControls: SharedFlow<RemoteAction> = _guestControls.asSharedFlow()

    private var pump: Job? = null

    /** Opens the socket. Joining a room is a separate, later step. */
    fun connect() {
        if (pump == null) {
            pump = launch { client.events.collect(::onEvent) }
        }
        _state.update { it.copy(connection = ConnectionState.Connecting, error = null) }
        client.connect()
    }

    fun disconnect() {
        client.disconnect()
        _state.value = ListenTogetherState()
    }

    fun createRoom(username: String, inPerson: Boolean = false) =
        launch {
            pendingUsername = username.trim()
            pendingInPerson = inPerson
            val participant = InPersonRoom.participant(pendingUsername, inPerson)
            if (!client.send(MessageTypes.CREATE_ROOM, CreateRoomPayload(username = participant))) {
                _state.update { it.copy(error = "Not connected") }
            }
        }

    fun joinRoom(
        roomCode: String,
        username: String,
        inPerson: Boolean = false,
    ) = launch {
        pendingUsername = username.trim()
        pendingInPerson = inPerson
        val code = roomCode.trim().uppercase()
        _state.update { it.copy(pendingJoinCode = code, error = null) }
        val participant = InPersonRoom.participant(pendingUsername, inPerson)
        val sent = client.send(MessageTypes.JOIN_ROOM, JoinRoomPayload(roomCode = code, username = participant))
        if (!sent) {
            _state.update { it.copy(pendingJoinCode = null, error = "Not connected") }
        }
    }

    /** Gives up on a join that has not been answered. Local only — the server needs no message. */
    fun cancelJoin() = _state.update { it.copy(pendingJoinCode = null) }

    /** Leaves and closes the connection, as desktop does; the next Start or Join reconnects. */
    fun leaveRoom() =
        launch {
            client.send(MessageTypes.LEAVE_ROOM, LeaveRoomPayload())
            disconnect()
        }

    fun approveJoin(userId: String) =
        launch {
            client.send(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId = userId))
            _state.update { s -> s.copy(joinRequests = s.joinRequests.filterNot { it.userId == userId }) }
        }

    /**
     * Turning it on also lets in whoever is already waiting. Their rows go when `user_joined`
     * comes back, so an approval lost to a dropped socket is sent again when the server re-sends
     * the request.
     */
    fun setAutoAdmit(on: Boolean) {
        if (autoAdmit == on) return
        autoAdmit = on
        val waiting = toAdmit(_state.value, on)
        if (waiting.isNotEmpty()) {
            launch { waiting.forEach { client.send(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId = it)) } }
        }
    }

    /** Host: let guests control playback, or stop. Sent at once when hosting, on taking the role otherwise. */
    fun setAllowGuests(on: Boolean) {
        allowGuests = on
        announceGuestControl()
    }

    /**
     * As host, brings the room's flag to our choice: on taking the role (the server starts every
     * host at off) and on a reconnect (a change made while the socket was down was lost). An old
     * server ignores the message.
     */
    private fun announceGuestControl() {
        val s = _state.value
        if (!s.inRoom || !s.isHost || s.guestControl == allowGuests) return
        val on = allowGuests
        _state.update { it.copy(guestControl = on) }
        launch { client.send(MessageTypes.SET_GUEST_CONTROL, GuestControlPayload(on)) }
    }

    /**
     * Guest, in a room whose host lets guests control it: sends [action] to the host, whose app runs
     * it and broadcasts the result. False otherwise (also with no live socket), and the caller goes
     * on as before.
     */
    fun guestControl(action: RemoteAction): Boolean {
        val s = _state.value
        if (!s.inRoom || s.isHost || !s.guestControl || !s.isConnected) return false
        launch { client.send(MessageTypes.REMOTE, RemotePayload(action)) }
        return true
    }

    fun rejectJoin(userId: String) =
        launch {
            client.send(MessageTypes.REJECT_JOIN, RejectJoinPayload(userId = userId))
            _state.update { s -> s.copy(joinRequests = s.joinRequests.filterNot { it.userId == userId }) }
        }

    fun approveSuggestion(suggestionId: String) =
        launch {
            client.send(MessageTypes.APPROVE_SUGGESTION, ApproveSuggestionPayload(suggestionId = suggestionId))
            dropSuggestion(suggestionId)
        }

    fun rejectSuggestion(suggestionId: String) =
        launch {
            client.send(MessageTypes.REJECT_SUGGESTION, RejectSuggestionPayload(suggestionId = suggestionId))
            dropSuggestion(suggestionId)
        }

    fun kickUser(userId: String) =
        launch { client.send(MessageTypes.KICK_USER, KickUserPayload(userId = userId)) }

    fun transferHost(userId: String) =
        launch { client.send(MessageTypes.TRANSFER_HOST, TransferHostPayload(newHostId = userId)) }

    /** One coroutine for the lot, so the host gets them in order. */
    fun suggestTracks(tracks: List<TrackInfo>) =
        launch { tracks.forEach { client.send(MessageTypes.SUGGEST_TRACK, SuggestTrackPayload(trackInfo = it)) } }

    /**
     * Publishes one transport command to the room. Host only — the server ignores it from a guest.
     *
     * `capturedAtServerTime` is what lets a late-arriving PLAY still land on the right position:
     * the receiver advances [position] by however long the frame spent in flight, measured on the
     * SERVER's clock rather than its own. Sending 0 (an uncalibrated clock) is safe — the receiver
     * treats it as "unknown" and uses the raw position.
     */
    fun sendPlaybackAction(
        action: String,
        trackId: String,
        position: Long,
        trackInfo: TrackInfo?,
        queue: List<TrackInfo> = emptyList(),
        queueTitle: String = "",
        /** change_track only: whether the new track plays. */
        playing: Boolean? = null,
        /** change_track: the host's shuffle and repeat, for the guests' buttons. */
        shuffle: Boolean? = null,
        repeat: String? = null,
    ) = launch {
        client.send(
            MessageTypes.PLAYBACK_ACTION,
            PlaybackActionPayload(
                playing = playing,
                action = action,
                trackId = trackId,
                position = position,
                trackInfo = trackInfo,
                // Carried on the SAME message as the track deliberately. Sent separately they are
                // two independent sends with no ordering guarantee, and a queue arriving after the
                // track means the guest has already committed to a one-track queue — it then plays
                // its own next song and the room splits one track later.
                queue = queue,
                queueTitle = queueTitle,
                capturedAtServerTime = client.serverNow() ?: 0L,
                shuffle = shuffle,
                repeat = repeat,
            ),
        )
    }

    /** Publishes what comes next, with the host's shuffle and repeat. Host only; guests take the host's order verbatim. */
    fun sendQueue(
        tracks: List<TrackInfo>,
        queueTitle: String,
        shuffle: Boolean,
        repeat: String,
    ) = launch {
        client.send(
            MessageTypes.PLAYBACK_ACTION,
            PlaybackActionPayload(
                action = PlaybackActions.SYNC_QUEUE,
                queue = tracks,
                queueTitle = queueTitle,
                capturedAtServerTime = client.serverNow() ?: 0L,
                shuffle = shuffle,
                repeat = repeat,
            ),
        )
    }

    /** See `ServerClock.positionAt` — corrects a room position for time spent in flight. */
    fun positionAt(
        position: Long,
        isPlaying: Boolean,
    ): Long = client.positionAt(position, _state.value.lastActionServerTime, isPlaying)

    /**
     * Asks the server for the room's current state.
     *
     * This is how a guest rejoins the room's timeline after driving its own transport: the server
     * answers `sync_state` with the live position, so pressing play lands where everyone else
     * actually is rather than where this device happened to stop.
     */
    fun requestSync() =
        launch {
            client.send(MessageTypes.REQUEST_SYNC, null)
        }

    fun clearError() = _state.update { it.copy(error = null) }

    fun release() {
        client.release()
        pump = null
    }

    private fun dropSuggestion(id: String) =
        _state.update { s -> s.copy(suggestions = s.suggestions.filterNot { it.suggestionId == id }) }

    private fun onEvent(event: ListenTogetherEvent) {
        when (event) {
            is ListenTogetherEvent.Connected ->
                _state.update { it.socketOpened(event) }


            is ListenTogetherEvent.Disconnected ->
                _state.update {
                    if (event.willRetry) {
                        it.copy(connection = ConnectionState.Connecting)
                    } else {
                        // Losing the socket loses the room with it; leaving the room UI up would
                        // offer controls that silently do nothing.
                        ListenTogetherState(connection = ConnectionState.Failed(event.reason ?: "Disconnected"))
                    }
                }

            is ListenTogetherEvent.Message -> onMessage(event.type, event.payload)
        }
    }

    private fun onMessage(
        type: String,
        payload: Any?,
    ) {
        when (type) {
            MessageTypes.ROOM_CREATED -> {
                val p = payload as? RoomCreatedPayload ?: return
                _state.update {
                    it.copy(
                        roomCode = p.roomCode,
                        selfUserId = p.userId,
                        isHost = true,
                        inPerson = pendingInPerson,
                        // The server sends no member list for a brand-new room: the host is alone
                        // in it, and USER_JOINED carries everyone who arrives afterwards.
                        members = listOf(RoomMember(p.userId, pendingUsername, isHost = true, isConnected = true)),
                    )
                }
                announceGuestControl()
            }

            MessageTypes.JOIN_APPROVED -> {
                val p = payload as? JoinApprovedPayload ?: return
                val inPerson = pendingInPerson
                if (inPerson != InPersonRoom.hasCompatibleHost(p.state)) {
                    disconnect()
                    _state.update { it.copy(error = "Incompatible room") }
                    return
                }
                // Ask for the current state explicitly: JoinApproved carries whatever the server
                // last heard, which is nothing at all if the host has not issued a command yet.
                launch { client.send(MessageTypes.REQUEST_SYNC, null) }
                _state.update {
                    it.copy(
                        roomCode = p.roomCode,
                        selfUserId = p.userId,
                        isHost = false,
                        inPerson = inPerson,
                        pendingJoinCode = null,
                        members = p.state?.users.orEmpty().map { u -> u.toMember() },
                        queue = p.state?.queue.orEmpty(),
                        currentTrack = p.state?.currentTrack,
                        isPlaying = p.state?.isPlaying ?: false,
                        position = p.state?.position ?: 0L,
                        guestControl = p.state?.guestControl ?: false,
                        shuffle = p.state?.shuffle ?: false,
                        repeat = p.state?.repeat.orEmpty(),
                    )
                }
            }

            // The server's flag is the truth after a drop; as host, ours may need sending again.
            MessageTypes.RECONNECTED -> {
                val resumed = payload as? ReconnectedPayload ?: return
                val st = resumed.state ?: return
                val current = _state.value
                if (current.inPerson && (resumed.isHost != current.isHost || !InPersonRoom.hasCompatibleHost(st))) {
                    leaveRoom()
                    return
                }
                _state.update {
                    it.copy(
                        connection = ConnectionState.Connected(""),
                        guestControl = st.guestControl,
                        shuffle = st.shuffle,
                        repeat = st.repeat.ifEmpty { it.repeat },
                        members = if (it.inPerson) st.users.map { user -> user.toMember() } else it.members,
                    )
                }
                if (current.inPerson && !current.isHost) requestSync()
                announceGuestControl()
            }

            MessageTypes.GUEST_CONTROL -> {
                val p = payload as? GuestControlPayload ?: return
                _state.update { it.copy(guestControl = p.on) }
            }

            MessageTypes.REMOTE -> {
                val action = (payload as? RemotePayload)?.action ?: return
                val now = clock.elapsedNow().inWholeMilliseconds
                if (guestGate.admit(_state.value.isHost, allowGuests, action, now)) _guestControls.tryEmit(action)
            }

            MessageTypes.JOIN_REJECTED ->
                _state.update {
                    it.copy(
                        pendingJoinCode = null,
                        error = (payload as? JoinRejectedPayload)?.reason?.ifBlank { null } ?: "The host declined",
                    )
                }

            MessageTypes.JOIN_REQUEST -> {
                val p = payload as? JoinRequestPayload ?: return
                if (_state.value.inPerson != InPersonRoom.compatible(p.username)) {
                    rejectJoin(p.userId)
                    return
                }
                if (joinAnswer(_state.value, p.userId, autoAdmit) == JoinAnswer.APPROVE) {
                    // The toast comes with `user_joined`, once they are actually in.
                    launch { client.send(MessageTypes.APPROVE_JOIN, ApproveJoinPayload(userId = p.userId)) }
                    return
                }
                _state.update { s ->
                    if (joinAnswer(s, p.userId, autoAdmit) == JoinAnswer.KNOWN) {
                        s
                    } else {
                        s.copy(joinRequests = s.joinRequests + PendingJoin(p.userId, InPersonRoom.displayName(p.username)))
                    }
                }
            }

            MessageTypes.USER_JOINED -> {
                val p = payload as? UserJoinedPayload ?: return
                var new = false
                _state.update { s ->
                    val rest = s.joinRequests.filterNot { it.userId == p.userId }
                    new = s.members.none { it.userId == p.userId }
                    if (new) {
                        s.copy(joinRequests = rest, members = s.members + RoomMember(p.userId, InPersonRoom.displayName(p.username), isHost = false, isConnected = true))
                    } else {
                        s.copy(joinRequests = rest)
                    }
                }
                // Nobody tapped anything, so the host would not know otherwise.
                if (new && autoAdmit && _state.value.isHost) _admitted.tryEmit(InPersonRoom.displayName(p.username))
            }

            MessageTypes.USER_LEFT -> {
                val p = payload as? UserLeftPayload ?: return
                _state.update { s -> s.copy(members = s.members.filterNot { it.userId == p.userId }) }
            }

            MessageTypes.USER_DISCONNECTED -> {
                val p = payload as? UserDisconnectedPayload ?: return
                _state.update { s -> s.copy(members = s.members.map { if (it.userId == p.userId) it.copy(isConnected = false) else it }) }
            }

            MessageTypes.USER_RECONNECTED -> {
                val p = payload as? UserReconnectedPayload ?: return
                _state.update { s -> s.copy(members = s.members.map { if (it.userId == p.userId) it.copy(isConnected = true) else it }) }
            }

            MessageTypes.HOST_CHANGED -> {
                val p = payload as? HostChangedPayload ?: return
                // A relay elects a successor when the owner leaves. A controller
                // must never take over the speaker or publish its private queue.
                if (_state.value.inPerson) {
                    leaveRoom()
                    return
                }
                _state.update { s ->
                    s.copy(
                        isHost = p.newHostId == s.selfUserId,
                        members = s.members.map { it.copy(isHost = it.userId == p.newHostId) },
                        // The server drops it with the role; the new host sets it again if they want.
                        guestControl = false,
                    )
                }
                announceGuestControl()
            }

            MessageTypes.KICKED ->
                _state.value =
                    ListenTogetherState(
                        connection = _state.value.connection,
                        error = (payload as? KickedPayload)?.reason ?: "Removed from the room",
                    )

            MessageTypes.SYNC_STATE -> {
                val p = payload as? SyncStatePayload ?: return
                _state.update {
                    it.copy(
                        currentTrack = p.currentTrack,
                        isPlaying = p.isPlaying,
                        position = p.position,
                        // Only replace the queue when the server actually sent one — sync_state
                        // with an empty queue means "nothing to say", not "the queue is empty".
                        queue = if (it.inPerson) p.queue else p.queue.ifEmpty { it.queue },
                        // The server worked the position out at lastUpdate. Left at the last
                        // command's time, positionAt added the time since then a second time and a
                        // guest resuming from a pause landed that far ahead of the room.
                        lastActionServerTime = p.lastUpdate,
                        guestControl = p.guestControl,
                        shuffle = p.shuffle,
                        repeat = p.repeat.ifEmpty { it.repeat },
                    )
                }
            }

            MessageTypes.SYNC_PLAYBACK, MessageTypes.PLAYBACK_ACTION -> {
                val p = payload as? PlaybackActionPayload ?: return
                _state.update {
                    it.copy(
                        currentTrack = p.trackInfo ?: it.currentTrack,
                        isPlaying =
                            when (p.action) {
                                // A Limusic host's track change says itself whether to play.
                                PlaybackActions.CHANGE_TRACK -> p.playing ?: it.isPlaying
                                PlaybackActions.PAUSE -> false
                                PlaybackActions.PLAY -> true
                                else -> it.isPlaying
                            },
                        position = if (p.action == PlaybackActions.SYNC_QUEUE) it.position else p.position,
                        queue = when {
                            it.inPerson && p.action == PlaybackActions.SYNC_QUEUE -> p.queue
                            it.inPerson && p.action == PlaybackActions.CHANGE_TRACK -> p.queue
                            else -> p.queue.ifEmpty { it.queue }
                        },
                        // sync_queue carries no time either, so the position above keeps its own.
                        lastActionServerTime =
                            if (p.action == PlaybackActions.SYNC_QUEUE) it.lastActionServerTime else p.capturedAtServerTime,
                        shuffle = p.shuffle ?: it.shuffle,
                        repeat = p.repeat ?: it.repeat,
                    )
                }
            }

            MessageTypes.SUGGESTION_RECEIVED -> {
                val p = payload as? SuggestionReceivedPayload ?: return
                val track = p.trackInfo ?: return
                _state.update { s ->
                    if (s.suggestions.any { it.suggestionId == p.suggestionId }) {
                        s
                    } else {
                        s.copy(suggestions = s.suggestions + PendingSuggestion(p.suggestionId, InPersonRoom.displayName(p.fromUsername), track))
                    }
                }
            }

            MessageTypes.ERROR -> {
                val p = payload as? ErrorPayload ?: return
                // `rate_limited` is about one message, not the session, and showing it would put an
                // alarming banner up for something the user cannot act on.
                if (p.code != "rate_limited") {
                    Logger.w(TAG, "Server error ${p.code}: ${p.message}")
                    // An error while waiting to be let in ends that wait — most often a bad code.
                    _state.update { it.serverError(p) }
                }
            }
        }
    }

    /**
     * The name the user typed, kept so ROOM_CREATED can name the host.
     *
     * The server echoes the room code and user id back but not the username it was given, and the
     * host has to appear in their own member list like everyone else.
     */
    private var pendingUsername: String = ""
    private var pendingInPerson = false
}

/**
 * Host: which guest controls to run. Only what a guest's player and queue send; adding goes through
 * suggestions, and replacing the queue, clearing it and Autoplay stay the host's. At most one track
 * change per [GUEST_SKIP_GAP_MS], since each is a stream resolve on the host's IP: a guest holding
 * Next must not turn into a burst of them.
 */
internal class GuestControlGate {
    private var lastSkipAt: Long? = null

    fun admit(
        isHost: Boolean,
        allowGuests: Boolean,
        action: RemoteAction,
        nowMs: Long,
    ): Boolean {
        if (!isHost || !allowGuests) return false
        return when (action) {
            RemoteAction.Play, RemoteAction.Pause, is RemoteAction.Seek, is RemoteAction.Remove, is RemoteAction.Move,
            is RemoteAction.SetShuffle, is RemoteAction.SetRepeat,
            -> true
            RemoteAction.Next, RemoteAction.Previous, is RemoteAction.PlayIndex -> {
                if (lastSkipAt?.let { nowMs - it < GUEST_SKIP_GAP_MS } == true) return false
                lastSkipAt = nowMs
                true
            }
            else -> false
        }
    }

    companion object {
        const val GUEST_SKIP_GAP_MS = 500L
    }
}

internal enum class JoinAnswer { APPROVE, ASK, KNOWN }

/**
 * What to do with a join request: approve it on the spot, list it for the host, or nothing (a
 * re-sent request already listed). A guest's own setting is not theirs to apply until they host.
 */
internal fun joinAnswer(
    state: ListenTogetherState,
    userId: String,
    autoAdmit: Boolean,
): JoinAnswer =
    when {
        autoAdmit && state.isHost -> JoinAnswer.APPROVE
        state.joinRequests.any { it.userId == userId } -> JoinAnswer.KNOWN
        else -> JoinAnswer.ASK
    }

/** Who to let in when auto-admit is set to [on]: everyone waiting, if on and hosting. */
internal fun toAdmit(
    state: ListenTogetherState,
    on: Boolean,
): List<String> = if (on && state.isHost) state.joinRequests.map { it.userId } else emptyList()

private fun UserInfo.toMember() =
    RoomMember(
        userId = userId,
        username = InPersonRoom.displayName(username),
        isHost = isHost,
        isConnected = isConnected,
    )
