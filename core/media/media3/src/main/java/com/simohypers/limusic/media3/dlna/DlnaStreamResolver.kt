package com.simohypers.limusic.media3.dlna

import com.simohypers.limusic.common.MERGING_DATA_TYPE
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.domain.repository.StreamRepository
import com.simohypers.limusic.media3.cast.CastStreamResolver
import com.simohypers.limusic.media3.cast.RemoteStreamResolver
import kotlinx.coroutines.flow.lastOrNull

/** AAC only: WiiM did not play Opus over DLNA. Nothing is cached, so local playback keeps its own. */
internal class DlnaStreamResolver(
    private val streamRepository: StreamRepository,
    private val dataStoreManager: DataStoreManager,
) : RemoteStreamResolver {
    override suspend fun resolve(mediaId: String): CastStreamResolver.ResolvedStream? =
        streamRepository
            .getAacStream(dataStoreManager, mediaId.removePrefix(MERGING_DATA_TYPE.VIDEO))
            .lastOrNull()
            ?.let { url ->
                // The URL names its own format, so the label says what was really sent.
                val kbps = if (Regex("[?&]itag=141(&|$)").containsMatchIn(url)) 256 else 129
                CastStreamResolver.ResolvedStream(url, "audio/mp4", "AAC $kbps kbps")
            }

    override suspend fun invalidate(mediaId: String) = Unit
}
