package com.simohypers.limusic.media3.dlna

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.withContext

/** What the output picker needs from DLNA. */
@UnstableApi
object DlnaController {
    internal var player: DlnaPlayer? = null
        private set
    private val level = MutableStateFlow<Int?>(null)

    /** The connected speaker's volume (0..100) as last read or set. */
    val volumeLevel: StateFlow<Int?> = level.asStateFlow()
    private val found = MutableStateFlow<List<DlnaDevice>>(emptyList())
    private val connected = MutableStateFlow<String?>(null)

    val devices: StateFlow<List<DlnaDevice>> = found.asStateFlow()
    val connectedId: StateFlow<String?> = connected.asStateFlow()

    /**
     * After a restart: if the renderer is still on the track we left it with, takes it over again
     * once the saved queue is back on that same track.
     */
    internal suspend fun resume(
        currentMediaId: () -> String?,
        playingHere: () -> Boolean,
        /** Moves the app's queue to this song, without playing it. */
        select: (String) -> Unit,
    ) {
        val renderer = player ?: return
        val session = renderer.savedSession() ?: return
        val (transport, position) =
            try {
                withContext(Dispatchers.IO) {
                    DlnaProtocol.action(session.device, "GetTransportInfo") to
                        DlnaProtocol.action(session.device, "GetPositionInfo")
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("DlnaController", "Could not ask ${session.device.name}: ${e.message}")
                return
            }
        val state = DlnaProtocol.value(transport, "CurrentTransportState")
        val uri = DlnaProtocol.value(position, "TrackURI")
        // With a list of its own the renderer may have moved on while the app was closed.
        val playing = session.queue.firstOrNull { it.second == uri }
        val now = if (playing != null) session.copy(mediaId = playing.first, url = playing.second) else session
        val ours = uri == now.url
        if (!ours || (state != "PLAYING" && state != "PAUSED_PLAYBACK")) {
            renderer.forgetSession()
            return
        }
        withTimeoutOrNull(20_000) { while (currentMediaId() == null) delay(300) } ?: return
        if (currentMediaId() != now.mediaId) select(now.mediaId)
        withTimeoutOrNull(10_000) { while (currentMediaId() != now.mediaId) delay(300) } ?: return
        // Let the restored track finish opening on the phone before it is handed over.
        delay(1_500)
        if (playingHere() || connected.value != null) return
        found.value = found.value.filterNot { it.id == session.device.id } + session.device
        connected.value = session.device.id
        Logger.i("DlnaController", "Taking ${session.device.name} back")
        renderer.adopt(
            now,
            state == "PLAYING",
            DlnaProtocol.parseTime(DlnaProtocol.value(position, "RelTime")),
        )
    }

    /** Out of 100, per volume key press. */
    const val VOLUME_STEP = 3

    fun isEnabled(context: Context): Boolean =
        context.packageName == "com.limusic.android.wiimlab" || context.packageName == "com.limusic.android.roomlab"

    internal fun createPlayer(
        context: Context,
        scope: CoroutineScope,
    ): DlnaPlayer =
        DlnaPlayer(context, scope) { disconnect(stopRenderer = false) }.also { player = it }

    private val volumeLock = Mutex()
    private var volume: Pair<String, Int>? = null
    private var volumeAt = 0L

    /**
     * Moves the connected speaker's volume by [delta] and returns its name and new level (0..100).
     * The level is always read from the speaker first, so a press never jumps to a stale value.
     */
    suspend fun stepVolume(delta: Int): Pair<String, Int>? = changeVolume { it + delta }

    suspend fun setVolume(target: Int) {
        changeVolume { target }
    }

    suspend fun refreshVolume() {
        changeVolume { it }
    }

    private suspend fun changeVolume(change: (Int) -> Int): Pair<String, Int>? =
        volumeLock.withLock {
            val device = found.value.firstOrNull { it.id == connected.value } ?: return null
            try {
                withContext(Dispatchers.IO) {
                    val fresh = volume?.first == device.id && SystemClock.elapsedRealtime() - volumeAt < 3_000
                    val current = (if (fresh) volume?.second else DlnaProtocol.volume(device)) ?: return@withContext null
                    val next = change(current).coerceIn(0, 100)
                    if (next != current) DlnaProtocol.setVolume(device, next)
                    volume = device.id to next
                    volumeAt = SystemClock.elapsedRealtime()
                    level.value = next
                    device.name to next
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logger.w("DlnaController", "Volume failed: ${e.message}")
                null
            }
        }

    /** Searches the network until cancelled; devices that stop answering stay listed. */
    suspend fun discover() =
        coroutineScope {
            while (isActive) {
                try {
                    val seen =
                        withContext(Dispatchers.IO) {
                            DlnaProtocol
                                .search()
                                .map { async { runCatching { DlnaProtocol.describe(it) }.getOrNull() } }
                                .awaitAll()
                                .filterNotNull()
                        }
                    found.value = (seen + found.value).distinctBy { it.id }.sortedBy { it.name }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Logger.w("DlnaController", "Discovery failed: ${e.message}")
                }
                delay(10_000)
            }
        }

    private val main = Handler(Looper.getMainLooper())

    /** Main thread. [delayMs] lets a Cast session on the same speaker finish closing first. */
    fun connect(
        id: String,
        delayMs: Long = 0,
    ) {
        val device = found.value.firstOrNull { it.id == id } ?: return
        main.removeCallbacksAndMessages(null)
        level.value = null
        connected.value = id
        main.postDelayed({ player?.connect(device) }, delayMs)
    }

    /** Main thread. */
    fun disconnect(stopRenderer: Boolean = true) {
        main.removeCallbacksAndMessages(null)
        connected.value = null
        level.value = null
        player?.disconnect(stopRenderer)
    }
}
