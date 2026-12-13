package com.simohypers.limusic.media3.service

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.player.GenericCastState
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import com.simohypers.limusic.domain.mediaservice.queue.QueueState
import com.simohypers.limusic.domain.mediaservice.queue.absorbAutoplay
import com.simohypers.limusic.domain.mediaservice.queue.insertQueued
import com.simohypers.limusic.domain.mediaservice.queue.move
import com.simohypers.limusic.domain.mediaservice.queue.removeAt
import com.simohypers.limusic.domain.mediaservice.queue.retainUpcoming
import com.simohypers.limusic.media3.exoplayer.DelegatingForwardingPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [28, 35, 36])
class QueueSessionPlayerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val queue = QueueState()
    private val data = MutableStateFlow<QueueData?>(null)
    private val index = MutableStateFlow(0)
    private val cast = MutableStateFlow(GenericCastState.NOT_CASTING)
    private val jumps = mutableListOf<Int>()

    private val handler = Proxy.newProxyInstance(
        MediaPlayerHandler::class.java.classLoader,
        arrayOf(MediaPlayerHandler::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getQueueData" -> data
            "getCurrentSongIndex" -> index
            "getCastState" -> cast
            "currentOrderIndex" -> queue.current
            "playMediaItemInMediaSource" -> jumps.add(args[0] as Int)
            else -> error("Unexpected handler call: ${method.name}")
        }
    } as MediaPlayerHandler

    @After
    fun tearDown() = scope.cancel()

    // Only the physical deck is simulated. Media3 builds the real Timeline and dispatches events.
    private class Deck(vararg ids: String, current: Int = 0) : SimpleBasePlayer(Looper.getMainLooper()) {
        val seeks = mutableListOf<Int>()
        private val snapshot = State.Builder()
            .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
            .setPlaylist(ids.mapIndexed { i, id ->
                MediaItemData.Builder(i)
                    .setMediaItem(MediaItem.Builder().setMediaId(id).build())
                    .setDurationUs(180_000_000)
                    .setIsSeekable(true)
                    .build()
            })
            .setCurrentMediaItemIndex(current)
            .setPlaybackState(if (ids.isEmpty()) Player.STATE_IDLE else Player.STATE_READY)
            .setPlayWhenReady(true, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .build()

        override fun getState() = snapshot

        override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
            seeks.add(mediaItemIndex)
            return Futures.immediateVoidFuture()
        }
    }

    private fun track(id: String) = Track(
        album = null, artists = null, duration = null, durationSeconds = 180,
        isAvailable = true, isExplicit = false, likeStatus = null, thumbnails = emptyList(),
        title = id, videoId = id, videoType = null, category = null, feedbackTokens = null, resultType = null,
    )

    private fun publish() {
        data.value = QueueData(data = QueueData.Data(listTracks = queue.items.toList()))
        index.value = queue.current
    }

    private fun session(deck: Player, ids: List<String>, at: Int = 0): QueueSessionPlayer {
        queue.items = ids.map(::track).toMutableList()
        queue.current = at
        publish()
        return QueueSessionPlayer(deck, handler, scope)
    }

    private fun assertOrder(player: Player) {
        assertEquals(queue.items.size, player.mediaItemCount)
        assertEquals(queue.current, player.currentMediaItemIndex)
        assertEquals(queue.items.map { it.videoId }, List(player.mediaItemCount) { player.getMediaItemAt(it).mediaId })
    }

    @Test
    fun gaplessPreloadNeverTruncatesTheQueue() {
        for (size in listOf(1, 2, 50, 500, 1000)) {
            val ids = List(size) { "song-$it" }
            val deck = Deck(*ids.take(2).toTypedArray())
            val player = session(deck, ids)
            assertOrder(player)
            assertTrue(player.isCommandAvailable(Player.COMMAND_SEEK_TO_MEDIA_ITEM))
            player.seekToDefaultPosition(size - 1)
            if (size == 1) assertEquals(listOf(0), deck.seeks) else {
                assertEquals(listOf(size - 1), jumps)
                assertTrue(deck.seeks.isEmpty())
                jumps.clear()
            }
        }
    }

    @Test
    fun repeatedCrossfadesReuseUnchangedRowsAndKeepLongQueueAddressable() {
        val ids = List(1000) { "song-$it" }
        val forwarding = DelegatingForwardingPlayer(Deck(ids[480]))
        val player = session(forwarding, ids, 480)
        val unchanged = player.getMediaItemAt(999)
        for (i in 481..510) {
            if (i % 2 == 0) {
                queue.current = i
                publish()
            }
            forwarding.swapDelegate(Deck(ids[i]))
            forwarding.notifyMediaItemChanged()
            if (i % 2 != 0) {
                queue.current = i
                publish()
            }
            assertEquals(1000, player.mediaItemCount)
            assertEquals(i, player.currentMediaItemIndex)
            assertEquals(ids[i], player.currentMediaItem?.mediaId)
            assertSame(unchanged, player.getMediaItemAt(999))
        }
        player.seekToDefaultPosition(998)
        assertEquals(listOf(998), jumps)
    }

    @Test
    fun crossfadeWithIndexFirstConvergesAfterPreloadedPlayerSwap() {
        val forwarding = DelegatingForwardingPlayer(Deck("a"))
        val player = session(forwarding, listOf("a", "b", "c"))
        assertOrder(player)
        queue.current = 1
        publish()
        forwarding.swapDelegate(Deck("b"))
        forwarding.notifyMediaItemChanged()
        assertOrder(player)
        assertEquals("b", player.currentMediaItem?.mediaId)
        assertTrue(player.isPlaying)
    }

    @Test
    fun crossfadeWithDeckFirstRejectsAStaleJumpAndPicksUpEdits() {
        val forwarding = DelegatingForwardingPlayer(Deck("a"))
        val player = session(forwarding, listOf("a", "b", "c", "d"))
        assertOrder(player)
        val incoming = Deck("b")
        forwarding.swapDelegate(incoming)
        forwarding.notifyMediaItemChanged()
        player.seekToDefaultPosition(3)
        assertTrue(jumps.isEmpty())
        assertTrue(incoming.seeks.isEmpty())
        queue.current = 1
        assertTrue(queue.move(3, 2))
        publish()
        assertOrder(player)
        player.seekToDefaultPosition(2)
        assertEquals(listOf(2), jumps)
        assertEquals("d", player.getMediaItemAt(2).mediaId)
    }

    @Test
    fun switchingPlaylistsDuringCrossfadeIgnoresTheOutgoingDeck() {
        val forwarding = DelegatingForwardingPlayer(Deck("old"))
        val player = session(forwarding, listOf("old", "next"))
        assertOrder(player)
        queue.items = mutableListOf(track("first"), track("second"), track("last"))
        queue.current = 1
        publish()
        forwarding.swapDelegate(Deck("next"))
        forwarding.notifyMediaItemChanged()
        player.seekToDefaultPosition(2)
        assertTrue(jumps.isEmpty())
        forwarding.swapDelegate(Deck("second"))
        forwarding.notifyMediaItemChanged()
        assertOrder(player)
        assertEquals("second", player.currentMediaItem?.mediaId)
    }

    @Test
    fun repeatedSongAtTheEndOfALongQueueKeepsItsOwnIndex() {
        val ids = List(1000) { "song-${it % 10}" }
        val deck = Deck("song-8", "song-9", current = 1)
        val player = session(deck, ids, 999)
        assertOrder(player)
        player.seekToDefaultPosition(999)
        assertEquals(listOf(1), deck.seeks)
        player.seekToDefaultPosition(9)
        assertEquals(listOf(9), jumps)
        player.seekToDefaultPosition(1000)
        assertEquals(listOf(9), jumps)
    }

    @Test
    fun editsAndAutoplayKeepTheCurrentTrackAndManualAdditions() {
        val player = session(Deck("b"), listOf("a", "b"), 1)
        assertEquals(2, queue.absorbAutoplay(listOf(track("b"), track("c"), track("d"))))
        publish()
        assertOrder(player)
        queue.insertQueued(listOf(track("manual")), next = true, from = null, dedupe = false, whole = false)
        publish()
        assertOrder(player)
        assertEquals("manual", player.getMediaItemAt(2).mediaId)
        assertTrue(queue.removeAt(0))
        publish()
        assertOrder(player)
        assertTrue(queue.retainUpcoming { !it.autoplay })
        publish()
        assertOrder(player)
        assertEquals(listOf("b", "manual"), queue.items.map { it.videoId })
    }

    @Test
    fun emptyQueueAndResetDoNotRestorePreviousRows() {
        val forwarding = DelegatingForwardingPlayer(Deck())
        val player = session(forwarding, emptyList())
        assertTrue(player.currentTimeline.isEmpty)
        queue.items = mutableListOf(track("a"), track("b"))
        publish()
        forwarding.swapDelegate(Deck("a"))
        forwarding.notifyMediaItemChanged()
        assertOrder(player)
        player.setMediaItems(emptyList())
        assertOrder(player)
        queue.items.clear()
        publish()
        forwarding.swapDelegate(Deck())
        forwarding.notifyMediaItemChanged()
        assertTrue(player.currentTimeline.isEmpty)
        player.seekToDefaultPosition(1)
        assertTrue(jumps.isEmpty())
    }

    @Test
    fun aRemoteDeckOwnsItsOwnTimelineAndSeekIndices() {
        val deck = Deck("a", "remote")
        val player = session(deck, listOf("a", "local", "tail"))
        assertOrder(player)
        cast.value = GenericCastState(isRemote = true)
        assertEquals("remote", player.getMediaItemAt(1).mediaId)
        player.seekToDefaultPosition(1)
        assertEquals(listOf(1), deck.seeks)
        assertTrue(jumps.isEmpty())
        cast.value = GenericCastState.NOT_CASTING
        assertOrder(player)
    }
}
