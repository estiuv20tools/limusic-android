package com.simohypers.limusic.media3.exoplayer

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CrossfadeRampTest {
    @Test
    fun startsOnlyWhenDueAndNeverUsesMoreThanHalfTheOutgoingTrack() {
        assertNull(fadeDueMs(-1, 20_000, 5000))
        assertNull(fadeDueMs(500, 1000, 5000))
        assertNull(fadeDueMs(14_999, 20_000, 5000))
        assertEquals(5000L, fadeDueMs(15_000, 20_000, 5000))
        assertEquals(400L, fadeDueMs(19_600, 20_000, 5000))
        assertEquals(0L, fadeDueMs(20_010, 20_000, 5000))
        assertNull(fadeDueMs(1999, 4000, 5000))
        assertEquals(2000L, fadeDueMs(2000, 4000, 5000))
    }

    @Test
    fun incomingDurationAndPlaybackSpeedBoundTheOverlap() {
        assertEquals(5000L, overlapMs(5000, -1, 1f))
        assertEquals(5000L, overlapMs(5000, 120_000, 1f))
        assertEquals(2000L, overlapMs(5000, 4000, 1f))
        assertEquals(1000L, overlapMs(5000, 4000, 2f))
        assertEquals(4000L, overlapMs(5000, 4000, 0.5f))
    }

    @Test
    fun fiveSecondRampTracksVolumeChangesAndEndsAtTheRequestedLevel() = runTest {
        var previous = 1f
        var count = 0
        val volume = { if (currentTime < 2500) 1f else 0.6f }
        rampVolumes(5000, volume) { outgoing, incoming ->
            count++
            assertTrue(outgoing in 0f..previous)
            assertTrue(incoming in 0f..volume())
            assertEquals(volume(), outgoing + incoming, 0.00001f)
            assertEquals(count / 100f * volume(), incoming, 0.00001f)
            previous = outgoing
        }
        assertEquals(100, count)
        assertEquals(5000L, currentTime)
        assertEquals(0f, previous, 0f)
    }

    @Test
    fun cancelledFadeCannotOverwriteTheNextSelection() = runTest {
        val times = mutableListOf<Long>()
        val fade = launch { rampVolumes(5000, { 1f }) { _, _ -> times.add(currentTime) } }
        advanceTimeBy(175)
        fade.cancel()
        advanceUntilIdle()
        assertEquals(listOf(50L, 100L, 150L), times)
    }

    @Test
    fun lateTickStillCompletesTheHandoff() = runTest {
        rampVolumes(0, { 0.7f }) { outgoing, incoming ->
            assertEquals(0f, outgoing, 0f)
            assertEquals(0.7f, incoming, 0f)
        }
        assertEquals(50L, currentTime)
    }
}
