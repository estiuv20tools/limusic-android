package com.simohypers.limusic.media3.dlna

import androidx.media3.common.DeviceInfo
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class DlnaPlayerTest {
    @Test
    fun announcesThatPlaybackTurnedRemoteAndBack() {
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val player = DlnaPlayer(RuntimeEnvironment.getApplication(), scope)
        val types = mutableListOf<Int>()
        player.addListener(
            object : Player.Listener {
                override fun onDeviceInfoChanged(deviceInfo: DeviceInfo) {
                    types += deviceInfo.playbackType
                }
            },
        )

        player.connect(DlnaDevice("uuid:1", "Sala", "http://127.0.0.1:1/control"))
        shadowOf(player.applicationLooper).idle()
        player.disconnect()
        shadowOf(player.applicationLooper).idle()
        scope.cancel()

        assertEquals(listOf(DeviceInfo.PLAYBACK_TYPE_REMOTE, DeviceInfo.PLAYBACK_TYPE_LOCAL), types)
    }

    @Test
    fun takesBackARendererStillPlayingOurTrackWithoutTouchingIt() {
        val asked = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/control") { exchange ->
            asked += exchange.requestHeaders.getFirst("SOAPACTION").substringAfter('#').trim('"')
            val body = "<a><CurrentTransportState>PLAYING</CurrentTransportState><TrackURI>http://example.test/old</TrackURI></a>"
            exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val scope = CoroutineScope(Dispatchers.Main)
        val player = DlnaPlayer(RuntimeEnvironment.getApplication(), scope)
        val device = DlnaDevice("uuid:1", "Sala", "http://127.0.0.1:${server.address.port}/control")

        player.adopt(DlnaPlayer.Session(device, "song", "http://example.test/old"), playing = true, positionMs = 60_000)
        // What the handoff does next: a freshly resolved URL for the same song.
        player.setMediaItem(
            MediaItem
                .Builder()
                .setMediaId("song")
                .setUri("http://example.test/new")
                .build(),
        )
        player.playWhenReady = false
        player.prepare()
        repeat(20) {
            shadowOf(player.applicationLooper).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }

        assertTrue(player.isPlaying)
        assertTrue(player.currentPosition >= 0)
        assertTrue(asked.none { it == "SetAVTransportURI" || it == "Play" || it == "Pause" || it == "Stop" })
        scope.cancel()
        server.stop(0)
    }

    @Test
    fun letsGoOfARendererAnotherSourceTookOver() {
        val url = "http://example.test/a?x=1&y=2"
        var shownUri = url
        var transport = "PLAYING"
        val asked = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/control") { exchange ->
            val action = exchange.requestHeaders.getFirst("SOAPACTION").substringAfter('#').trim('"')
            asked += action
            val body =
                "<a><CurrentTransportState>$transport</CurrentTransportState>" +
                    "<TrackURI>${DlnaProtocol.escape(shownUri)}</TrackURI></a>"
            exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val scope = CoroutineScope(Dispatchers.Main)
        var takenOver = false
        val player = DlnaPlayer(RuntimeEnvironment.getApplication(), scope) { takenOver = true }

        fun runFor(
            ms: Long,
            done: () -> Boolean = { false },
        ) {
            val deadline = System.currentTimeMillis() + ms
            while (!done() && System.currentTimeMillis() < deadline) {
                shadowOf(player.applicationLooper).idleFor(Duration.ofMillis(100))
                Thread.sleep(20)
            }
        }

        player.connect(DlnaDevice("uuid:1", "Sala", "http://127.0.0.1:${server.address.port}/control"))
        player.setMediaItem(MediaItem.fromUri(url))
        player.playWhenReady = true
        player.prepare()
        runFor(5_000) { player.isPlaying }
        assertTrue(player.isPlaying)

        shownUri = "spotify:track:abc"
        transport = "PAUSED_PLAYBACK"
        asked.clear()
        runFor(8_000) { takenOver }
        scope.cancel()
        server.stop(0)

        assertTrue(takenOver)
        assertFalse(player.playWhenReady)
        assertTrue(asked.none { it == "Play" || it == "Pause" || it == "Stop" })
    }

    @Test
    fun handsAListToARendererThatKeepsOneAndFollowsIt() {
        var shownUri = "http://example.test/a"
        val asked = CopyOnWriteArrayList<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/control") { exchange ->
            asked += exchange.requestHeaders.getFirst("SOAPACTION").substringAfter('#').trim('"')
            val body =
                "<a><CurrentTransportState>PLAYING</CurrentTransportState><TrackURI>$shownUri</TrackURI>" +
                    "<TrackSource>${DlnaProtocol.QUEUE_NAME}</TrackSource></a>"
            exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val scope = CoroutineScope(Dispatchers.Main)
        var takenOver = false
        val player = DlnaPlayer(RuntimeEnvironment.getApplication(), scope) { takenOver = true }
        val control = "http://127.0.0.1:${server.address.port}/control"

        fun song(id: String) =
            MediaItem
                .Builder()
                .setMediaId(id)
                .setUri("http://example.test/$id")
                .build()

        fun runFor(
            ms: Long,
            done: () -> Boolean = { false },
        ) {
            val deadline = System.currentTimeMillis() + ms
            while (!done() && System.currentTimeMillis() < deadline) {
                shadowOf(player.applicationLooper).idleFor(Duration.ofMillis(100))
                Thread.sleep(20)
            }
        }

        player.connect(DlnaDevice("uuid:1", "Sala", control, queueUrl = control))
        player.setMediaItem(song("a"))
        player.playWhenReady = true
        player.prepare()
        runFor(5_000) { player.isPlaying }
        player.addMediaItem(song("b"))
        player.addMediaItem(song("c"))
        runFor(3_000) { asked.count { it == "AppendTracksInQueueEx" } == 2 }
        assertEquals(listOf("CreateQueue", "PlayQueueWithIndex"), asked.filter { it == "CreateQueue" || it == "PlayQueueWithIndex" })
        assertEquals(2, asked.count { it == "AppendTracksInQueueEx" })
        assertEquals(listOf("a", "b", "c"), player.savedSession()?.queue?.map { it.first })

        // The speaker's own "next" button.
        shownUri = "http://example.test/b"
        runFor(5_000) { player.currentMediaItemIndex == 1 }
        assertEquals("b", player.currentMediaItem?.mediaId)

        // Skipping in the app plays that row of the list, without building another.
        asked.clear()
        shownUri = "http://example.test/c"
        player.seekTo(2, 0)
        runFor(2_000)
        assertTrue(asked.contains("PlayQueueWithIndex"))
        assertFalse(asked.contains("CreateQueue"))

        // An address it does not know, but still out of its own list: not another source.
        shownUri = "http://example.test/somewhere-else"
        runFor(4_000) { takenOver }
        assertTrue(asked.contains("GetInfoEx"))
        assertFalse(takenOver)
        shownUri = "http://example.test/c"

        asked.clear()
        player.removeMediaItems(2, 3)
        runFor(3_000) { asked.contains("RemoveTracksInQueue") }
        assertTrue(asked.contains("RemoveTracksInQueue"))
        assertFalse(takenOver)
        scope.cancel()
        server.stop(0)
    }

    @Test
    fun saysNotPlayingOnlyOnceItIsLocalWhenItIsLetGo() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/control") { exchange ->
            val body = "<a><CurrentTransportState>PLAYING</CurrentTransportState><TrackURI>http://example.test/a</TrackURI></a>"
            exchange.sendResponseHeaders(200, body.toByteArray().size.toLong())
            exchange.responseBody.use { it.write(body.toByteArray()) }
        }
        server.start()
        val scope = CoroutineScope(Dispatchers.Main)
        val player = DlnaPlayer(RuntimeEnvironment.getApplication(), scope) {}
        val stops = mutableListOf<Int>()
        player.addListener(
            object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (!isPlaying) stops += player.deviceInfo.playbackType
                }
            },
        )

        player.connect(DlnaDevice("uuid:1", "Sala", "http://127.0.0.1:${server.address.port}/control"))
        player.setMediaItem(
            MediaItem
                .Builder()
                .setMediaId("a")
                .setUri("http://example.test/a")
                .build(),
        )
        player.playWhenReady = true
        player.prepare()
        val deadline = System.currentTimeMillis() + 5_000
        while (!player.isPlaying && System.currentTimeMillis() < deadline) {
            shadowOf(player.applicationLooper).idleFor(Duration.ofMillis(100))
            Thread.sleep(20)
        }
        assertTrue(player.isPlaying)
        stops.clear()

        player.disconnect()
        shadowOf(player.applicationLooper).idle()

        assertEquals(listOf(DeviceInfo.PLAYBACK_TYPE_LOCAL), stops)
        scope.cancel()
        server.stop(0)
    }
}
