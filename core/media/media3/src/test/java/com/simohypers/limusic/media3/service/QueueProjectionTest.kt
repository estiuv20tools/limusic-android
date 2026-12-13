package com.simohypers.limusic.media3.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueProjectionTest {
    @Test
    fun repeatedTracksKeepTheirOwnIndex() {
        val ids = listOf("a", "b", "a")
        val queue = requireNotNull(QueueProjection.create(ids, 2, "a"))
        assertEquals(2, queue.current)
        assertTrue(queue.matches(0, ids))
        assertTrue(queue.matches(1, ids))
        assertFalse(queue.matches(-1, ids))
        assertFalse(queue.matches(ids.size, ids))
    }

    @Test
    fun noProjectionUntilDeckAndQueueAgree() {
        assertNull(QueueProjection.create(emptyList(), 0, "a"))
        assertNull(QueueProjection.create(listOf("a"), -1, "a"))
        assertNull(QueueProjection.create(listOf("a"), 1, "a"))
        assertNull(QueueProjection.create(listOf("a", "b"), 1, "a"))
        assertNull(QueueProjection.create(listOf(""), 0, ""))
    }

    @Test
    fun reorderedOrRemovedRowsInvalidateAnOldSelection() {
        val ids = listOf("a", "b", "c")
        val old = requireNotNull(QueueProjection.create(ids, 0, "a"))
        val shuffled = listOf("c", "a", "b")
        assertFalse(old.matches(1, shuffled))
        assertFalse(old.matches(1, listOf("a", "c")))
        val fresh = requireNotNull(QueueProjection.create(shuffled, 1, "a"))
        assertTrue(fresh.matches(2, shuffled))
    }
}
