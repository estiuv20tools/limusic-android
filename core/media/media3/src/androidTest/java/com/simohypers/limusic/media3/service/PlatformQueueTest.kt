package com.simohypers.limusic.media3.service

import android.media.session.MediaController
import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.simohypers.limusic.domain.data.model.browse.album.Track
import com.simohypers.limusic.domain.data.player.GenericCastState
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.lang.reflect.Proxy
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Verify the actual framework queue exposed to a platform controller, including IPC. */
@UnstableApi
@RunWith(AndroidJUnit4::class)
class PlatformQueueTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun eventually(check: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!check()) {
            assertTrue("Platform queue did not converge", SystemClock.elapsedRealtime() < deadline)
            SystemClock.sleep(100)
        }
    }

    @Test
    fun platformPublishesLongQueueAcceptsSelectionAndSurvivesControllerRecreation() {
        val tracks = List(1000) { i ->
            Track(
                album = null, artists = null, duration = null, durationSeconds = 180,
                isAvailable = true, isExplicit = false, likeStatus = null, thumbnails = null,
                title = "Canción $i", videoId = "id-$i", videoType = null,
                category = null, feedbackTokens = null, resultType = null,
            )
        }
        val data = MutableStateFlow(QueueData(data = QueueData.Data(listTracks = tracks)))
        val index = MutableStateFlow(500)
        val cast = MutableStateFlow(GenericCastState.NOT_CASTING)
        val jumps = LinkedBlockingQueue<Int>()
        val handler = Proxy.newProxyInstance(
            MediaPlayerHandler::class.java.classLoader,
            arrayOf(MediaPlayerHandler::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getQueueData" -> data
                "getCurrentSongIndex" -> index
                "getCastState" -> cast
                "currentOrderIndex" -> index.value
                "playMediaItemInMediaSource" -> jumps.add(args[0] as Int)
                else -> error("Unexpected handler call: ${method.name}")
            }
        } as MediaPlayerHandler
        // A source with a URI is required by ExoPlayer. Never prepare or play the synthetic items.
        fun item(i: Int) = MediaItem.Builder().setMediaId("id-$i").setUri("asset:///test-$i.mp3").build()
        val scope = CoroutineScope(Dispatchers.Main.immediate)
        lateinit var deck: ExoPlayer
        lateinit var session: MediaSession
        instrumentation.runOnMainSync {
            deck = ExoPlayer.Builder(context).build()
            deck.setMediaItems(listOf(item(500), item(501)))
            session = MediaSession.Builder(context, QueueSessionPlayer(deck, handler, scope)).build()
        }
        try {
            val controller = MediaController(context, session.platformToken)
            eventually { controller.queue?.size == tracks.size && controller.playbackState?.activeQueueItemId == 500L }
            val rows = requireNotNull(controller.queue)
            assertEquals(tracks.map { it.videoId }, rows.map { it.description.mediaId })
            assertEquals("Canción 999", rows.last().description.title.toString())
            controller.transportControls.skipToQueueItem(rows.last().queueId)
            assertEquals(999, jumps.poll(10, TimeUnit.SECONDS))
            instrumentation.runOnMainSync {
                index.value = 999
                deck.setMediaItem(item(999))
            }
            val reconnected = MediaController(context, session.platformToken)
            eventually { reconnected.playbackState?.activeQueueItemId == 999L && reconnected.queue?.size == 1000 }
            instrumentation.runOnMainSync {
                deck.clearMediaItems()
                data.value = QueueData()
                index.value = 0
            }
            eventually { reconnected.queue.isNullOrEmpty() }
            assertTrue(jumps.isEmpty())
        } finally {
            instrumentation.runOnMainSync {
                scope.cancel()
                session.release()
                deck.release()
            }
        }
    }
}
