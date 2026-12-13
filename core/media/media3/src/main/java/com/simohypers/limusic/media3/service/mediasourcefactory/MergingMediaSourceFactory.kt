package com.simohypers.limusic.media3.service.mediasourcefactory

import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.simohypers.limusic.common.AudioFiles
import com.simohypers.limusic.common.Connectivity
import com.simohypers.limusic.common.DownloadTwins
import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.domain.data.player.HlsAudioFallbacks
import com.simohypers.limusic.domain.data.player.LiveStreamRegistry
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.media3.extension.isFullyCached
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

@UnstableApi
internal class MergingMediaSourceFactory(
    private val defaultMediaSourceFactory: DefaultMediaSourceFactory,
    // HLS over plain HTTP, for live broadcasts only — see LiveStreamPlayback.kt.
    private val liveStreamMediaSourceFactory: MediaSource.Factory,
    private val dataStoreManager: DataStoreManager,
    private val downloadCache: Cache,
    private val playerCache: Cache,
) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(drmSessionManagerProvider: DrmSessionManagerProvider): MediaSource.Factory {
        defaultMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        liveStreamMediaSourceFactory.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(loadErrorHandlingPolicy: LoadErrorHandlingPolicy): MediaSource.Factory {
        defaultMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        liveStreamMediaSourceFactory.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = defaultMediaSourceFactory.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val hlsAudio = HlsAudioFallbacks.isActive(mediaItem.mediaId)
        if (LiveStreamRegistry.isLive(mediaItem.mediaId) || hlsAudio) {
            // One HLS playlist (a live broadcast's, or the audio of a song whose files are cut off,
            // #802): no merge, and none of the progressive resolver's caching or chunking.
            Logger.i("Merging Media Source", "${mediaItem.mediaId} is ${if (hlsAudio) "an HLS audio fallback" else "live"}; building an HLS source")
            return liveStreamMediaSourceFactory.createMediaSource(
                mediaItem
                    .buildUpon()
                    .setUri(LiveStreamPlaylistUri.forVideo(mediaItem.mediaId))
                    .setMimeType(MimeTypes.APPLICATION_M3U8)
                    .build(),
            )
        }
        Logger.d("Merging Media Source", mediaItem.mediaMetadata.description.toString())
        val getVideo = runBlocking(Dispatchers.IO) { dataStoreManager.watchVideoInsteadOfPlayingAudio.first() } == DataStoreManager.Values.TRUE
        Logger.d("Merging Media Source", getVideo.toString())
        if (mediaItem.mediaMetadata.description == MERGING_DATA_TYPE.VIDEO && getVideo && !isVideoUnreachable(mediaItem.mediaId)) {
            val videoItem =
                mediaItem
                    .buildUpon()
                    .setMediaId("${MERGING_DATA_TYPE.VIDEO}${mediaItem.mediaId}")
                    .setCustomCacheKey("${MERGING_DATA_TYPE.VIDEO}${mediaItem.mediaId}")
                    .build()
            return MergingMediaSource(
                defaultMediaSourceFactory.createMediaSource(videoItem),
                defaultMediaSourceFactory.createMediaSource(mediaItem),
            )
        } else {
            return defaultMediaSourceFactory.createMediaSource(mediaItem)
        }

//        val default = defaultMediaSourceFactory.createMediaSource(mediaItem.buildUpon().setMediaId("AUDIO-${mediaItem.mediaId}").build())
    }

    // A download holds the audio only, and one failing half fails the whole merged source, so its
    // video is streamed only on a network Android has checked, and not again on one it failed on.
    private fun isVideoUnreachable(mediaId: String): Boolean =
        (downloadCache.hasAudioOf(mediaId) || playerCache.isFullyCached(mediaId, 0L)) &&
            (!Connectivity.state.value.validated || mediaId in DroppedVideos)
}

/** Whether [videoId]'s audio is downloaded, as a file or in the download cache (a twin's copy counts). */
internal fun Cache.hasAudioOf(videoId: String): Boolean = DownloadTwins.saved(videoId).let { isFullyCached(it, 0L) || it in AudioFiles.files.value }

/**
 * Downloaded tracks whose video could not be had, with the network it failed on: they play their
 * audio alone until Android reports a new working network.
 */
internal object DroppedVideos {
    private val failedOn = ConcurrentHashMap<String, Int>()

    fun drop(videoId: String) {
        failedOn[videoId] = Connectivity.state.value.generation
    }

    operator fun contains(videoId: String) = failedOn[videoId] == Connectivity.state.value.generation
}
