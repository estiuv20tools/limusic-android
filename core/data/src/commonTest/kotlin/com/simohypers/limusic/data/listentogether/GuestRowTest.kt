package com.simohypers.limusic.data.listentogether

import com.simohypers.limusic.domain.data.model.listentogether.RoomTrack
import com.simohypers.limusic.domain.mediaservice.handler.QueueData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Desktop's `a_guest_row_is_counted_as_the_guest_sees_it`. */
class GuestRowTest {
    // The guest was sent b (playing), c, d: the row that can't cross the wire is not counted.
    private val q = listOf("aaaaaaaaaaa", "bbbbbbbbbbb", "LOCAL:/x.mp3", "ccccccccccc", "ddddddddddd")

    @Test
    fun hostPublishesTheSameUpcomingRowsTheGuestControls() {
        val tracks = q.map { RoomTrack(id = it, title = it, artist = "").toTrack() }
        val queue = QueueData(data = QueueData.Data(listTracks = tracks))
        assertEquals(listOf("ccccccccccc", "ddddddddddd"), queue.upcomingForRoom(1).map { it.videoId })
        assertEquals(emptyList(), queue.upcomingForRoom(q.lastIndex))
    }

    @Test
    fun aGuestRowIsCountedAsTheGuestSeesIt() {
        assertEquals(1, guestRow(q, 1, 0, "bbbbbbbbbbb"))
        assertEquals(3, guestRow(q, 1, 1, "ccccccccccc"))
        assertEquals(4, guestRow(q, 1, 2, null))
        assertNull(guestRow(q, 1, 3, null))
        // A Remove that crossed a reorder: the id wins over the place.
        assertEquals(4, guestRow(q, 1, 1, "ddddddddddd"))
        // Gone from the queue, or only in the history: nothing.
        assertNull(guestRow(q, 1, 1, "zzzzzzzzzzz"))
        assertNull(guestRow(q, 1, 1, "aaaaaaaaaaa"))
    }
}
