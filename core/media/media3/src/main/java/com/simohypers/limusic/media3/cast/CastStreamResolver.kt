package com.simohypers.limusic.media3.cast

import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.domain.extension.now
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.logger.Logger
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.lastOrNull

/**
 * Resolves a receiver-reachable stream URL for a Cast device.
 *
 * A [com.simohypers.limusic.domain.data.player.GenericMediaItem.uri] only carries the raw videoId —
 * the real HTTP URL is normally resolved lazily inside the local ExoPlayer pipeline
 * (ResolvingDataSource), which a remote receiver can never reach. This resolver runs the
 * same [StreamRepository] chain up-front so the receiver gets a self-contained URL.
 * Cast playback is audio-only: video-prefixed media ids are stripped and only audio
 * formats are used.
 */
/** Turns a media id into a URL a network receiver can fetch by itself. */
internal interface RemoteStreamResolver {
    suspend fun resolve(mediaId: String): CastStreamResolver.ResolvedStream?

    suspend fun invalidate(mediaId: String)
}

internal class CastStreamResolver(
    private val streamRepository: StreamRepository,
    private val dataStoreManager: DataStoreManager,
) : RemoteStreamResolver {
    internal data class ResolvedStream(
        val url: String,
        val mimeType: String,
        /** Human-readable format of [url], such as "Opus 138 kbps"; null when unknown. */
        val qualityLabel: String? = null,
    )

    override suspend fun resolve(mediaId: String): ResolvedStream? {
        val videoId = mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO)
        streamRepository.getNewFormat(videoId).lastOrNull()?.let { format ->
            val cachedUrl = format.audioUrl
            if (cachedUrl != null && format.expiredTime > now()) {
                val is403 = streamRepository.is403Url(cachedUrl).firstOrNull() != false
                if (!is403) {
                    Logger.d(TAG, "Resolved $videoId from cached format")
                    return ResolvedStream(
                        cachedUrl,
                        normalizeMimeType(format.mimeType),
                        castQualityLabel(format.codecs, format.bitrate),
                    )
                }
            }
        }
        val freshUrl =
            streamRepository
                .getStream(
                    dataStoreManager,
                    videoId,
                    isDownloading = false,
                    isVideo = false,
                ).lastOrNull() ?: return null
        val format = streamRepository.getNewFormat(videoId).lastOrNull()
        Logger.d(TAG, "Resolved $videoId from fresh extraction")
        return ResolvedStream(
            freshUrl,
            normalizeMimeType(format?.mimeType),
            castQualityLabel(format?.codecs, format?.bitrate),
        )
    }

    override suspend fun invalidate(mediaId: String) {
        streamRepository.invalidateFormat(mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO))
    }

    private fun normalizeMimeType(mimeType: String?): String =
        mimeType
            ?.substringBefore(';')
            ?.trim()
            ?.takeIf { it.isNotBlank() && it.startsWith("audio/") }
            ?: DEFAULT_AUDIO_MIME_TYPE

    companion object {
        private const val TAG = "CastStreamResolver"

        /** Default Media Receiver renders song metadata correctly only with an audio MIME type. */
        private const val DEFAULT_AUDIO_MIME_TYPE = "audio/mp4"
    }
}

/** WiiM Home shows no quality badge for Cast sessions, so the format travels as plain text. */
internal fun castQualityLabel(
    codecs: String?,
    bitrate: Int?,
): String? {
    val codec =
        when {
            codecs == null -> null
            codecs.contains("opus", ignoreCase = true) -> "Opus"
            codecs.contains("mp4a", ignoreCase = true) -> "AAC"
            else -> null
        }
    val kbps = bitrate?.takeIf { it > 0 }?.let { "${(it + 500) / 1000} kbps" }
    return listOfNotNull(codec, kbps).joinToString(" ").ifEmpty { null }
}
