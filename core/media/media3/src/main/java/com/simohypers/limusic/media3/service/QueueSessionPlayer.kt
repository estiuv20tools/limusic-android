package com.simohypers.limusic.media3.service

import androidx.media3.common.C
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.extension.toGenericMediaItem
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.media3.exoplayer.toMedia3MediaItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** The session sees the handler's play order. The active deck may also preload the next item. */
@UnstableApi
internal class QueueSessionPlayer(
    delegate: Player,
    private val handler: MediaPlayerHandler,
    scope: CoroutineScope,
) : ForwardingSimpleBasePlayer(delegate) {
    private var rows = emptyList<MediaItemData>()
    private var projection: QueueProjection? = null

    init {
        scope.launch {
            combine(handler.queueData, handler.currentSongIndex, handler.castState) { queue, _, cast ->
                if (cast.isRemote) null else queue?.data?.listTracks
            }.collect { tracks ->
                rows = tracks.orEmpty().mapIndexed { index, track -> track.row(index) }
                invalidateState()
            }
        }
    }

    override fun getState(): State {
        val original = super.getState()
        projection = null
        val deckIndex = original.currentMediaItemIndex
        if (handler.castState.value.isRemote || deckIndex !in 0 until original.timeline.windowCount) return original
        val window = original.timeline.getWindow(deckIndex, Timeline.Window())
        val queue = QueueProjection.create(
            rows.map { it.mediaItem.mediaId },
            handler.currentOrderIndex(),
            window.mediaItem.mediaId,
        )
            ?: return original
        val items = rows.toMutableList()
        items[queue.current] = items[queue.current].buildUpon()
            .setMediaItem(window.mediaItem)
            .setMediaMetadata(original.currentMetadata)
            .setLiveConfiguration(window.liveConfiguration)
            .setIsPlaceholder(window.isPlaceholder)
            .setTracks(original.currentTracks)
            .setDurationUs(window.durationUs)
            .setIsSeekable(window.isSeekable)
            .setIsDynamic(window.isDynamic)
            .setDefaultPositionUs(window.defaultPositionUs)
            .build()
        projection = queue
        return original.buildUpon()
            .setPlaylist(items)
            .setCurrentMediaItemIndex(queue.current)
            .setAvailableCommands(
                original.availableCommands.buildUpon()
                    .add(Player.COMMAND_GET_TIMELINE)
                    .add(Player.COMMAND_SEEK_TO_MEDIA_ITEM)
                    .build(),
            ).build()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        // SimpleMediaSessionCallback has already loaded the selection through the handler.
        // Forwarding its empty result would clear the newly prepared crossfade deck.
        if (mediaItems.isEmpty() && !handler.castState.value.isRemote) return Futures.immediateVoidFuture()
        return super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        val queue = projection
        if (queue == null || seekCommand != Player.COMMAND_SEEK_TO_MEDIA_ITEM) {
            return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        }
        // Legacy MediaSession uses the published index as its queue ID. Never pass it to a deck.
        val live = handler.queueData.value?.data?.listTracks.orEmpty()
        if (!handler.castState.value.isRemote && queue.matches(mediaItemIndex, live.map { it.videoId })) {
            if (mediaItemIndex == queue.current) {
                return super.handleSeek(player.currentMediaItemIndex, positionMs, seekCommand)
            }
            handler.playMediaItemInMediaSource(mediaItemIndex)
        }
        return Futures.immediateVoidFuture()
    }

    private fun Track.row(index: Int): MediaItemData {
        return MediaItemData.Builder("$index:$videoId")
            .setMediaItem(toGenericMediaItem().toMedia3MediaItem())
            .setDurationUs(durationSeconds?.takeIf { it > 0 }?.times(1_000_000L) ?: C.TIME_UNSET)
            .build()
    }
}
