package com.simohypers.limusic.media3.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray

/**
 * A DLNA renderer seen as a Media3 [Player], so the Cast queue handoff can drive it unchanged.
 * The renderer holds one track at a time; this player keeps the small window it was given and
 * loads the next one when the current track ends, so the phone has to stay running.
 *
 * Volume is left to the renderer on purpose: the adapter's `volume` is the app's own gain and
 * forwarding it would drive the speaker to full level.
 */
@UnstableApi
internal class DlnaPlayer(
    context: Context,
    private val scope: CoroutineScope,
    /** Another app or protocol put its own track on the renderer. */
    private val onTakenOver: () -> Unit = {},
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private class Entry(
        val uid: Long,
        val item: MediaItem,
    )

    private val wakeLock =
        (context.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "limusic:dlna")
            .apply { setReferenceCounted(false) }

    @Suppress("DEPRECATION")
    private val wifiLock =
        (context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "limusic:dlna")
            .apply { setReferenceCounted(false) }

    var device: DlnaDevice? = null
        private set

    /** What a renderer was last playing for us, kept on disk so a restarted app can find it again. */
    data class Session(
        val device: DlnaDevice,
        val mediaId: String,
        val url: String,
        /** The renderer's list, as (media id, url), when it holds one. */
        val queue: List<Pair<String, String>> = emptyList(),
    )

    private val store = context.getSharedPreferences("dlna_session", Context.MODE_PRIVATE)

    /** A stream the renderer is already playing: taken over as it is instead of being loaded. */
    private class Adoption(
        val mediaId: String,
        val url: String,
        val playing: Boolean,
        val positionMs: Long,
        val queue: List<Pair<String, String>>,
    )

    private var adoption: Adoption? = null

    fun savedSession(): Session? {
        val id = store.getString("id", null) ?: return null
        val name = store.getString("name", null) ?: return null
        val controlUrl = store.getString("control", null) ?: return null
        val mediaId = store.getString("media", null) ?: return null
        val url = store.getString("url", null) ?: return null
        val kind = DlnaKind.entries.firstOrNull { it.name == store.getString("kind", null) } ?: DlnaProtocol.kindOf(name)
        val rows = JSONArray(store.getString("list", "[]"))
        val list = (0 until rows.length()).map { rows.getJSONArray(it).run { getString(0) to getString(1) } }
        val device =
            DlnaDevice(id, name, controlUrl, store.getString("rendering", null), kind, store.getString("queue", null))
        return Session(device, mediaId, url, list)
    }

    fun forgetSession() = store.edit().clear().apply()

    private fun remember(
        target: DlnaDevice,
        mediaId: String,
        url: String,
    ) = store
        .edit()
        .putString("id", target.id)
        .putString("name", target.name)
        .putString("control", target.controlUrl)
        .putString("rendering", target.renderingUrl)
        .putString("kind", target.kind.name)
        .putString("media", mediaId)
        .putString("url", url)
        .putString("queue", target.queueUrl)
        .putString("list", JSONArray(remote.map { JSONArray(listOf(it.mediaId, it.url)) }).toString())
        .apply()

    /** Reconnects to a renderer still playing [session], without sending it anything. */
    fun adopt(
        session: Session,
        playing: Boolean,
        positionMs: Long,
    ) {
        adoption = Adoption(session.mediaId, session.url, playing, positionMs, session.queue)
        connect(session.device)
    }

    /** One row of the list the renderer holds, kept as its exact mirror. [uid] is -1 until an entry claims it. */
    private class Remote(
        var uid: Long,
        val mediaId: String,
        val url: String,
    )

    private var remote = mutableListOf<Remote>()

    /** The renderer's list is built but nothing has asked it to play it yet. */
    private var needsStart = false
    private var stoppedPolls = 0

    /** True when the renderer can hold a list of its own (WiiM). */
    val usesQueue: Boolean get() = device?.queueUrl != null

    private var entries = listOf<Entry>()
    private var index = 0
    private var nextUid = 0L
    private var prepared = false
    private var loadedUid = -1L
    private var startPositionMs = 0L
    /** Applied once the renderer has opened the stream: it refuses a seek before that. */
    private var pendingSeekMs = 0L
    private var askedAt = 0L
    private var playWhenReady = false
    private var repeat = Player.REPEAT_MODE_OFF
    private var state = Player.STATE_IDLE
    private var error: PlaybackException? = null
    private var positionMs = 0L
    private var positionAt = 0L
    private var durationMs = 0L

    /** The renderer has reported this track as playing, so a later STOPPED means something. */
    private var started = false

    /** What we handed the renderer, and whether it has confirmed playing exactly that. */
    private var loadedUrl = ""
    private var ownsRenderer = false
    private var foreignPolls = 0
    private var loadJob: Job? = null
    private var pollJob: Job? = null

    /** Keeps renderer commands in the order they were asked for. */
    private val commands = Mutex()

    fun connect(target: DlnaDevice) {
        if (device?.id == target.id) return
        if (device != null) disconnect()
        // SimpleBasePlayer takes its first snapshot lazily and reports only changes from it: without
        // one from before the connection, nobody hears that playback turned remote.
        getDeviceInfo()
        device = target
        wakeLock.acquire(6 * 60 * 60 * 1000L)
        wifiLock.acquire()
        Logger.i(TAG, "Connected to ${target.name}")
        invalidateState()
        pollJob = scope.launch { poll(target) }
    }

    /** [stopRenderer] is false when Cast takes over the same speaker: a late Stop would end it. */
    fun disconnect(stopRenderer: Boolean = true) {
        val old = device ?: return
        pollJob?.cancel()
        loadJob?.cancel()
        if (stopRenderer && loadedUid >= 0) send(old, "Stop")
        device = null
        adoption = null
        forgetSession()
        remote = mutableListOf()
        needsStart = false
        entries = emptyList()
        index = 0
        prepared = false
        loadedUid = -1
        state = Player.STATE_IDLE
        playWhenReady = false
        error = null
        setPosition(0)
        if (wakeLock.isHeld) wakeLock.release()
        if (wifiLock.isHeld) wifiLock.release()
        Logger.i(TAG, "Disconnected from ${old.name}")
        invalidateState()
    }

    override fun getState(): State {
        val connected = device != null
        return State
            .Builder()
            .setAvailableCommands(COMMANDS)
            .setDeviceInfo(
                DeviceInfo
                    .Builder(if (connected) DeviceInfo.PLAYBACK_TYPE_REMOTE else DeviceInfo.PLAYBACK_TYPE_LOCAL)
                    .build(),
            ).setPlayWhenReady(playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setRepeatMode(repeat)
            .setPlaylist(
                entries.map { entry ->
                    MediaItemData
                        .Builder(entry.uid)
                        .setMediaItem(entry.item)
                        .setIsSeekable(true)
                        .setDurationUs(
                            if (entry.uid == loadedUid && durationMs > 0) durationMs * 1000 else C.TIME_UNSET,
                        ).build()
                },
            ).setCurrentMediaItemIndex(if (entries.isEmpty()) C.INDEX_UNSET else index)
            .setPlaybackState(if (entries.isEmpty()) Player.STATE_IDLE else state)
            .setPlayerError(error)
            .setContentPositionMs(PositionSupplier { currentPositionEstimate() })
            .build()
    }

    override fun handleSetMediaItems(
        mediaItems: MutableList<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        entries = mediaItems.map { Entry(nextUid++, it) }
        index = if (startIndex == C.INDEX_UNSET) 0 else startIndex
        this.startPositionMs = if (startPositionMs == C.TIME_UNSET) 0 else startPositionMs
        setPosition(this.startPositionMs)
        error = null
        if (prepared) load()
        return done()
    }

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<*> {
        val added = mediaItems.map { Entry(nextUid++, it) }
        entries = entries.toMutableList().apply { addAll(index, added) }
        val target = device
        if (target != null && usesQueue && prepared) onQueue(target) { added.forEach { push(target, it) } }
        return done()
    }

    override fun handleRemoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
    ): ListenableFuture<*> {
        val removed = entries.subList(fromIndex, toIndex).map { it.uid }.toSet()
        val tail = toIndex >= entries.size
        entries = entries.filterNot { it.uid in removed }
        if (index >= toIndex) index -= toIndex - fromIndex
        index = index.coerceIn(0, maxOf(0, entries.lastIndex))
        val target = device
        if (target != null && usesQueue) {
            onQueue(target) {
                for (row in remote.indices.reversed()) {
                    // Cutting the end also cuts what an earlier run of the app left after it.
                    if (remote[row].uid in removed || (tail && remote[row].uid < 0)) {
                        DlnaProtocol.removeFromQueue(target, row + 1)
                        remote.removeAt(row)
                    }
                }
                rememberCurrent(target)
            }
        }
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        prepared = true
        error = null
        load()
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        setPosition(currentPositionEstimate())
        this.playWhenReady = playWhenReady
        askedAt = SystemClock.elapsedRealtime()
        val target = device
        if (target != null && prepared && loadedUid >= 0) {
            val row = remote.indexOfFirst { it.uid == loadedUid }
            if (playWhenReady && needsStart && row >= 0) {
                needsStart = false
                onQueue(target) { DlnaProtocol.playQueue(target, row + 1) }
            } else if (playWhenReady) {
                send(target, "Play", "<Speed>1</Speed>")
            } else {
                send(target, "Pause")
            }
        }
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        val to = if (positionMs == C.TIME_UNSET) 0 else positionMs
        val target = device
        if (mediaItemIndex != index && mediaItemIndex in entries.indices) {
            index = mediaItemIndex
            startPositionMs = to
            setPosition(to)
            if (prepared) load()
        } else if (target != null) {
            setPosition(to)
            send(target, "Seek", "<Unit>REL_TIME</Unit><Target>${DlnaProtocol.formatTime(to)}</Target>")
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        val target = device
        if (target != null && usesQueue) {
            onQueue(target) { DlnaProtocol.setQueueRepeatOne(target, repeatMode == Player.REPEAT_MODE_ONE) }
        }
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        prepared = false
        loadedUid = -1
        remote = mutableListOf()
        loadJob?.cancel()
        state = Player.STATE_IDLE
        device?.let { send(it, "Stop") }
        return done()
    }

    override fun handleSetPlaybackParameters(
        playbackParameters: androidx.media3.common.PlaybackParameters,
    ): ListenableFuture<*> = done()

    override fun handleRelease(): ListenableFuture<*> {
        disconnect()
        return done()
    }

    private fun load() {
        val target = device ?: return
        val entry = entries.getOrNull(index) ?: return
        loadJob?.cancel()
        val adopted = adoption
        adoption = null
        if (adopted != null && adopted.mediaId == entry.item.mediaId) {
            loadedUid = entry.uid
            loadedUrl = adopted.url
            ownsRenderer = true
            foreignPolls = 0
            started = true
            durationMs = 0
            startPositionMs = 0
            pendingSeekMs = 0
            playWhenReady = adopted.playing
            state = Player.STATE_READY
            setPosition(adopted.positionMs)
            needsStart = false
            remote = adopted.queue.map { Remote(-1, it.first, it.second) }.toMutableList()
            val row = remote.indexOfFirst { it.url == adopted.url }
            if (row >= 0) {
                remote[row].uid = entry.uid
                // Songs already played are dropped, so every earlier row has an entry to follow.
                if (row > 0) {
                    onQueue(target) {
                        repeat(row) {
                            DlnaProtocol.removeFromQueue(target, 1)
                            remote.removeAt(0)
                        }
                        rememberCurrent(target)
                    }
                }
            }
            return
        }
        loadedUid = entry.uid
        started = false
        durationMs = 0
        state = Player.STATE_BUFFERING
        val seekTo = startPositionMs
        startPositionMs = 0
        setPosition(seekTo)
        val url = entry.item.localConfiguration?.uri?.toString() ?: return fail("no stream URL")
        val metadata = entry.item.mediaMetadata
        val didl =
            DlnaProtocol.didl(
                url,
                metadata.title?.toString().orEmpty(),
                metadata.artist?.toString().orEmpty(),
                metadata.artworkUri?.toString(),
            )
        pendingSeekMs = seekTo
        ownsRenderer = false
        foreignPolls = 0
        if (usesQueue) {
            loadFromQueue(target, entry)
            return
        }
        loadedUrl = url
        remember(target, entry.item.mediaId, url)
        loadJob =
            scope.launch {
                try {
                    command(
                        target,
                        "SetAVTransportURI",
                        "<CurrentURI>${DlnaProtocol.escape(url)}</CurrentURI>" +
                            "<CurrentURIMetaData>${DlnaProtocol.escape(didl)}</CurrentURIMetaData>",
                    )
                    if (!playWhenReady) {
                        state = Player.STATE_READY
                        invalidateState()
                        return@launch
                    }
                    command(target, "Play", "<Speed>1</Speed>")
                    delay(START_TIMEOUT_MS)
                    if (!started && playWhenReady) fail("renderer did not start the stream")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail("${e.javaClass.simpleName}: ${e.message}")
                }
            }
    }

    private fun track(entry: Entry): QueueTrack? {
        val url = entry.item.localConfiguration?.uri?.toString() ?: return null
        val metadata = entry.item.mediaMetadata
        return QueueTrack(url, metadata.title?.toString().orEmpty(), metadata.artist?.toString().orEmpty(), metadata.artworkUri?.toString())
    }

    /** Plays [entry] out of the renderer's list, building the list first when it is not on it. */
    private fun loadFromQueue(
        target: DlnaDevice,
        entry: Entry,
    ) {
        loadedUrl = remote.firstOrNull { it.uid == entry.uid }?.url ?: track(entry)?.url.orEmpty()
        stoppedPolls = 0
        loadJob =
            scope.launch {
                try {
                    mutate {
                        var row = remote.indexOfFirst { it.uid == entry.uid }
                        if (row < 0) {
                            val rows = entries.dropWhile { it.uid != entry.uid }.mapNotNull { e -> track(e)?.let { e to it } }
                            DlnaProtocol.createQueue(target, rows.map { it.second })
                            remote = rows.map { (e, t) -> Remote(e.uid, e.item.mediaId, t.url) }.toMutableList()
                            row = 0
                        }
                        loadedUrl = remote[row].url
                        needsStart = !playWhenReady
                        if (playWhenReady) {
                            DlnaProtocol.playQueue(target, row + 1)
                            // The renderer may still be looping from another app.
                            DlnaProtocol.setQueueRepeatOne(target, repeat == Player.REPEAT_MODE_ONE)
                        } else {
                            // A renderer that was already playing the old list starts the new one by itself.
                            runCatching { DlnaProtocol.action(target, "Pause") }
                        }
                        rememberCurrent(target)
                    }
                    if (!playWhenReady) {
                        state = Player.STATE_READY
                        invalidateState()
                        return@launch
                    }
                    delay(START_TIMEOUT_MS)
                    if (!started && playWhenReady) fail("renderer did not start the queue")
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    fail("${e.javaClass.simpleName}: ${e.message}")
                }
            }
    }

    /** Adds [entry] to the renderer's list, or claims the row an earlier run already put there. */
    private fun push(
        target: DlnaDevice,
        entry: Entry,
    ) {
        if (remote.isEmpty() || remote.any { it.uid == entry.uid }) return
        val row = remote.indexOfLast { it.uid >= 0 } + 1
        if (row < remote.size) {
            if (remote[row].mediaId == entry.item.mediaId) {
                remote[row].uid = entry.uid
                return
            }
            // The queue changed since: what was left after this point is stale.
            while (remote.size > row) {
                DlnaProtocol.removeFromQueue(target, remote.size)
                remote.removeAt(remote.lastIndex)
            }
        }
        val track = track(entry) ?: return
        DlnaProtocol.appendQueue(target, listOf(track))
        remote.add(Remote(entry.uid, entry.item.mediaId, track.url))
        rememberCurrent(target)
    }

    /** One change to the renderer's list and its mirror at a time, never cut half way. */
    private suspend fun mutate(change: () -> Unit) =
        commands.withLock { withContext(NonCancellable + Dispatchers.IO) { change() } }

    private fun onQueue(
        target: DlnaDevice,
        change: () -> Unit,
    ) {
        scope.launch {
            try {
                mutate { if (device?.id == target.id) change() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Queue change failed: ${e.message}")
            }
        }
    }

    private fun rememberCurrent(target: DlnaDevice) {
        val current = remote.firstOrNull { it.uid == loadedUid } ?: return
        remember(target, current.mediaId, current.url)
    }

    /** The renderer moved along its list by itself, or from its own app: move with it. */
    private fun follow(
        trackUri: String,
        positionMs: Long,
    ) {
        if (!usesQueue || !ownsRenderer || trackUri == loadedUrl) return
        val now = remote.indexOfFirst { it.uid == loadedUid }
        val after = remote.drop(now + 1).firstOrNull { it.url == trackUri }
        val row = after ?: remote.lastOrNull { it.url == trackUri } ?: return
        val at = entries.indexOfFirst { it.uid == row.uid }
        if (at < 0) return
        Logger.i(TAG, "Renderer moved to another track of the queue")
        index = at
        loadedUid = row.uid
        loadedUrl = row.url
        started = true
        durationMs = 0
        pendingSeekMs = 0
        foreignPolls = 0
        setPosition(positionMs)
        device?.let { rememberCurrent(it) }
        invalidateState()
    }

    private suspend fun poll(target: DlnaDevice) {
        while (scope.isActive) {
            delay(1000)
            if (!prepared || loadedUid < 0 || error != null) continue
            val uid = loadedUid
            try {
                val info = withContext(Dispatchers.IO) { DlnaProtocol.action(target, "GetTransportInfo") }
                val position = withContext(Dispatchers.IO) { DlnaProtocol.action(target, "GetPositionInfo") }
                // A new track or another device took over while we were asking.
                if (uid != loadedUid || device?.id != target.id) continue
                val trackUri = DlnaProtocol.value(position, "TrackURI").orEmpty()
                follow(trackUri, DlnaProtocol.parseTime(DlnaProtocol.value(position, "RelTime")))
                // A track we do not know, after the renderer had confirmed ours.
                val unknown = ownsRenderer && trackUri != loadedUrl && remote.none { it.url == trackUri }
                var medium: String? = null
                if (unknown && usesQueue) {
                    // A renderer with a list says which list it plays from; ours is never "another source".
                    val info = withContext(Dispatchers.IO) { DlnaProtocol.action(target, "GetInfoEx") }
                    if (uid != loadedUid || device?.id != target.id) continue
                    medium = DlnaProtocol.value(info, "PlayMedium")
                    if (DlnaProtocol.value(info, "TrackSource") == DlnaProtocol.QUEUE_NAME) {
                        Logger.w(TAG, "Unknown track in our own list (medium $medium)")
                        foreignPolls = 0
                        continue
                    }
                }
                if (takenOver(trackUri)) {
                    Logger.i(TAG, "Foreign source: medium $medium, scheme ${trackUri.substringBefore(':', "none")}")
                    letGo()
                    continue
                }
                // Never read state or position from a track that is not ours.
                if (unknown) continue
                apply(
                    DlnaProtocol.value(info, "CurrentTransportState"),
                    DlnaProtocol.parseTime(DlnaProtocol.value(position, "RelTime")),
                    DlnaProtocol.parseTime(DlnaProtocol.value(position, "TrackDuration")),
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "Status poll failed: ${e.message}")
            }
        }
    }

    private fun takenOver(trackUri: String): Boolean {
        if (trackUri == loadedUrl) {
            if (!ownsRenderer) Logger.i(TAG, "Renderer confirmed our track")
            ownsRenderer = true
            foreignPolls = 0
            return false
        }
        // A song of our own list that no entry has claimed yet.
        if (remote.any { it.url == trackUri }) return false
        // Two polls in a row, and only once the renderer has echoed our URL back: otherwise a
        // renderer that rewrites URLs would look taken over from the start.
        if (ownsRenderer) foreignPolls++
        return foreignPolls >= 2
    }

    /** Hand playback back, paused, without sending the renderer anything: it is no longer ours. */
    private fun letGo() {
        Logger.i(TAG, "Another source took over ${device?.name}")
        setPosition(currentPositionEstimate())
        playWhenReady = false
        invalidateState()
        onTakenOver()
    }

    private fun apply(
        transport: String?,
        position: Long,
        duration: Long,
    ) {
        if (duration > 0) durationMs = duration
        when (transport) {
            "PLAYING" -> {
                stoppedPolls = 0
                // Right after a pause the renderer can still say PLAYING.
                if (started && !playWhenReady && !justAsked()) playWhenReady = true
                if (!started && pendingSeekMs > 0) {
                    device?.let { send(it, "Seek", "<Unit>REL_TIME</Unit><Target>${DlnaProtocol.formatTime(pendingSeekMs)}</Target>") }
                    setPosition(pendingSeekMs)
                    pendingSeekMs = 0
                } else {
                    setPosition(position)
                }
                started = true
                state = Player.STATE_READY
            }

            "PAUSED_PLAYBACK" -> {
                if (started && !justAsked()) playWhenReady = false
                state = Player.STATE_READY
                setPosition(position)
            }

            "STOPPED" -> {
                if (!started) return
                // Between two songs of a list the renderer can say STOPPED for a moment.
                val more = usesQueue && remote.indexOfFirst { it.uid == loadedUid } in 0 until remote.lastIndex
                if (more && ++stoppedPolls < 3) return
                val reachedEnd = durationMs <= 0 || currentPositionEstimate() >= durationMs - END_MARGIN_MS
                started = false
                if (reachedEnd) {
                    advance()
                    return
                }
                // Stopped from the speaker or another app.
                playWhenReady = false
                state = Player.STATE_READY
            }
        }
        invalidateState()
    }

    private fun justAsked(): Boolean = SystemClock.elapsedRealtime() - askedAt < 3_000

    private fun advance() {
        when {
            repeat == Player.REPEAT_MODE_ONE -> load()
            index < entries.lastIndex -> {
                index++
                setPosition(0)
                load()
            }
            else -> {
                loadedUid = -1
                state = Player.STATE_ENDED
            }
        }
        invalidateState()
    }

    private fun fail(reason: String) {
        Logger.e(TAG, "Playback failed: $reason")
        error = PlaybackException(reason, null, PlaybackException.ERROR_CODE_REMOTE_ERROR)
        state = Player.STATE_IDLE
        prepared = false
        loadedUid = -1
        invalidateState()
    }

    private fun setPosition(ms: Long) {
        positionMs = ms
        positionAt = SystemClock.elapsedRealtime()
    }

    private fun currentPositionEstimate(): Long {
        val advancing = playWhenReady && started && state == Player.STATE_READY
        val estimate = positionMs + if (advancing) SystemClock.elapsedRealtime() - positionAt else 0
        return if (durationMs > 0) estimate.coerceAtMost(durationMs) else estimate
    }

    private fun send(
        target: DlnaDevice,
        name: String,
        arguments: String = "",
    ) {
        scope.launch {
            try {
                command(target, name, arguments)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w(TAG, "$name failed: ${e.message}")
            }
        }
    }

    private suspend fun command(
        target: DlnaDevice,
        name: String,
        arguments: String = "",
    ) {
        commands.withLock { withContext(Dispatchers.IO) { DlnaProtocol.action(target, name, arguments) } }
    }

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    private companion object {
        const val TAG = "DlnaPlayer"
        const val START_TIMEOUT_MS = 15_000L
        const val END_MARGIN_MS = 5_000

        val COMMANDS: Player.Commands =
            Player.Commands
                .Builder()
                .addAll(
                    Player.COMMAND_PLAY_PAUSE,
                    Player.COMMAND_PREPARE,
                    Player.COMMAND_STOP,
                    Player.COMMAND_RELEASE,
                    Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SET_REPEAT_MODE,
                    Player.COMMAND_SET_SPEED_AND_PITCH,
                    Player.COMMAND_SET_MEDIA_ITEM,
                    Player.COMMAND_CHANGE_MEDIA_ITEMS,
                    Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                    Player.COMMAND_GET_TIMELINE,
                    Player.COMMAND_GET_METADATA,
                    Player.COMMAND_GET_DEVICE_VOLUME,
                ).build()
    }
}
