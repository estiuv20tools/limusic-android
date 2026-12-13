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
}
