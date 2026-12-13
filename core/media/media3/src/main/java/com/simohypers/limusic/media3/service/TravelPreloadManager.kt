package com.simohypers.limusic.media3.service

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.domain.data.player.LiveStreamRegistry
import com.simohypers.limusic.domain.data.player.HlsAudioFallbacks
import com.simohypers.limusic.domain.data.player.PlaybackRefusals
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.manager.TravelMode
import com.simohypers.limusic.domain.manager.TravelOptions
import com.simohypers.limusic.domain.manager.TravelReserve
import com.simohypers.limusic.domain.manager.TravelState
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.media3.extension.isFullyCached
import com.simohypers.limusic.media3.service.download.DownloadUtils
import com.simohypers.limusic.media3.service.mediasourcefactory.hasAudioOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

@UnstableApi
internal class TravelPreloadManager(
    private val context: Context,
    private val handler: MediaPlayerHandler,
    private val player: Player,
    private val cache: SimpleCache,
    private val downloads: SimpleCache,
    private val audio: DownloadUtils,
    private val store: DataStoreManager,
    private val linked: () -> Boolean,
) {
    private val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val written = AtomicLong()
    private val limit = 500L * 1024 * 1024

    suspend fun run() {
        combine(TravelOptions.observe(store), TravelMode.carSessions) { options, cars ->
            options.takeIf { it.active(cars > 0) }
        }.distinctUntilChanged().collectLatest { options ->
            if (options == null) {
                written.set(0)
                return@collectLatest
            }
            try {
                monitor(options)
            } finally {
                TravelMode.reserve.value = null
            }
        }
    }

    private fun allowed(mobile: Boolean): Boolean {
        val caps = network.getNetworkCapabilities(network.activeNetwork) ?: return false
        return travelNetworkAllowed(
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
            Build.VERSION.SDK_INT >= 28 && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_ROAMING),
            mobile,
        )
    }

    private fun streamingOnly(id: String) = LiveStreamRegistry.isLive(id) || HlsAudioFallbacks.isActive(id)
    private fun local(id: String) = !streamingOnly(id) && (downloads.hasAudioOf(id) || cache.isFullyCached(id, 0L))
    private fun space() = written.get() < limit && context.cacheDir.usableSpace > 256L * 1024 * 1024

    // Only this loop touches the player. Cache reads and the single cancellable writer run on IO.
    private suspend fun monitor(options: TravelOptions) = supervisorScope {
        var job: Job? = null
        var writing: String? = null
        val retryAfter = mutableMapOf<String, Long>()
        val stall = TravelStall()
        var lastNetwork = -1
        while (isActive) {
            delay(1000)
            val index = handler.currentOrderIndex()
            val queue = handler.queueData.value?.data?.listTracks
            val id = queue?.getOrNull(index)?.videoId
            val blocked = when {
                linked() || handler.castState.value.isRemote -> TravelState.REMOTE
                handler.followingRoom -> TravelState.FOLLOWING
                else -> null
            }
            if (blocked != null || queue == null || id == null || id != player.currentMediaItem?.mediaId) {
                job?.cancel()
                TravelMode.reserve.value = blocked?.let { TravelReserve(0, options.minutes, it) }
                stall.shouldSkip(null, 0L)
                continue
            }
            val net = Connectivity.state.value
            if (net.generation != lastNetwork) {
                retryAfter.clear()
                lastNetwork = net.generation
            }
            val now = SystemClock.elapsedRealtime()
            retryAfter.entries.removeAll { it.value <= now }
            val position = (player.currentPosition.coerceAtLeast(0) / 1000).toInt()
            val duration = (player.duration.coerceAtLeast(0L) / 1000).toInt()
            val window = queue.subList(index, minOf(queue.size, index + 120)).toList()
            val deferred = retryAfter.keys + window.map { it.videoId }.filter(::streamingOnly)
            val plan = withContext(Dispatchers.IO) {
                planTravel(window.mapIndexed { offset, track ->
                    val seconds = if (offset == 0) (duration.takeIf { it > 0 } ?: track.durationSeconds ?: 0) - position
                        else track.durationSeconds ?: 0
                    TravelTrack(track.videoId, seconds, local(track.videoId))
                }, options.minutes * 60, deferred, !net.validated && options.skip)
            }
            if (handler.currentOrderIndex() != index || handler.queueData.value?.data?.listTracks !== queue ||
                linked() || handler.castState.value.isRemote || handler.followingRoom) continue

            // Give buffered audio and transient signal drops a chance before moving past a gap.
            val shouldWait = !net.validated && options.skip && player.playWhenReady &&
                player.playbackState == Player.STATE_BUFFERING && plan.fallback != null &&
                !local(id) && !LiveStreamRegistry.isLive(id)
            if (stall.shouldSkip(if (shouldWait) index to id else null, now) &&
                plan.fallback != null && !Connectivity.state.value.validated &&
                local(window[plan.fallback].videoId)) {
                handler.playMediaItemInMediaSource(index + plan.fallback)
                continue
            }

            val state = when {
                !net.validated -> TravelState.OFFLINE
                plan.seconds >= options.minutes * 60 -> TravelState.READY
                !player.playWhenReady -> TravelState.PAUSED
                !allowed(options.mobile) -> TravelState.NETWORK_LIMIT
                !space() -> TravelState.STORAGE_LIMIT
                plan.next == null || !player.isPlaying || PlaybackRefusals.blocked.value != null ||
                    streamingOnly(plan.next) -> TravelState.WAITING
                else -> TravelState.FILLING
            }
            TravelMode.reserve.value = TravelReserve(plan.seconds, options.minutes, state)
            val wanted = plan.next.takeIf { state == TravelState.FILLING }
            if (wanted != writing) job?.cancel()
            if (wanted != null && job?.isCompleted != false) {
                writing = wanted
                job = launch {
                    try {
                        runInterruptible(Dispatchers.IO) { fill(wanted, options.mobile) }
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (error: Exception) {
                        Logger.w("Travel", "Preload stopped: ${error.javaClass.simpleName}")
                    }
                    if (!local(wanted)) retryAfter[wanted] = SystemClock.elapsedRealtime() + 60_000
                }
            }
        }
    }

    private fun fill(id: String, mobile: Boolean) {
        if (local(id) || !allowed(mobile) || !space()) return
        val request = DataSpec.Builder().setUri(id).setKey(id).build()
        var checked = 0L
        CacheWriter(audio.travelSource(), request, null) { _, _, added ->
            written.addAndGet(added)
            val now = SystemClock.elapsedRealtime()
            if (written.get() >= limit || now - checked >= 500) {
                checked = now
                if (!allowed(mobile) || !space()) throw IOException("Travel limit reached")
            }
        }.cache()
    }
}
