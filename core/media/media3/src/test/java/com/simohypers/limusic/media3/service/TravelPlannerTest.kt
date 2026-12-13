package com.simohypers.limusic.media3.service

import com.simohypers.limusic.domain.manager.TravelOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TravelPlannerTest {
    private val current = TravelTrack("playing", 60, true)
    private val cached = TravelTrack("saved", 240, true)
    private val missing = TravelTrack("new", 180, false)

    @Test fun completePrefixCountsCurrentRemainderAndStopsAtTarget() {
        val plan = planTravel(listOf(current, cached, missing), 300, emptySet(), false)
        assertEquals(300, plan.seconds)
        assertNull(plan.next)
    }

    @Test fun gapNeverInflatesContinuousReserve() {
        val plan = planTravel(listOf(current, missing, cached), 900, emptySet(), false)
        assertEquals(60, plan.seconds)
        assertEquals("new", plan.next)
        assertEquals(2, plan.fallback)
    }

    @Test fun offlineSkipCanIncludeLaterCompleteTracks() {
        val plan = planTravel(listOf(current, missing, cached), 900, emptySet(), true)
        assertEquals(300, plan.seconds)
        assertEquals(2, plan.fallback)
    }

    @Test fun partialCurrentTrackComesFirst() {
        val plan = planTravel(listOf(current.copy(complete = false), missing), 900, emptySet(), false)
        assertEquals(0, plan.seconds)
        assertEquals("playing", plan.next)
        assertNull(plan.fallback)
    }

    @Test fun unknownLengthsNeverCountAsGuaranteedMinutes() {
        assertEquals(0, planTravel(listOf(current.copy(seconds = 0), cached), 900, emptySet(), false).seconds)
    }

    @Test fun reorderedAndFailedTracksChangePriority() {
        val added = missing.copy(id = "guest")
        val queue = listOf(current, added, missing)
        assertEquals("guest", planTravel(queue, 900, emptySet(), false).next)
        assertEquals("new", planTravel(queue, 900, setOf("guest"), false).next)
    }

    @Test fun defaultIsOffAndAutoOnlyRequiresAnActiveSession() {
        assertFalse(TravelOptions().active(true))
        val auto = TravelOptions(enabled = true, auto = true)
        assertFalse(auto.active(false))
        assertTrue(auto.active(true))
    }

    @Test fun skippingNeedsEightContinuousSecondsAndDoesNotRepeat() {
        val stall = TravelStall()
        val song = 3 to "playing"
        assertFalse(stall.shouldSkip(song, 0))
        assertFalse(stall.shouldSkip(song, 7999))
        assertTrue(stall.shouldSkip(song, 8000))
        assertFalse(stall.shouldSkip(song, 8100))
    }

    @Test fun signalRecoveryAndTrackChangesCancelTheSkip() {
        val stall = TravelStall()
        assertFalse(stall.shouldSkip(3 to "a", 0))
        assertFalse(stall.shouldSkip(null, 7000))
        assertFalse(stall.shouldSkip(3 to "a", 8500))
        assertFalse(stall.shouldSkip(4 to "b", 16500))
    }

    @Test fun networkPolicyIsOptInAndExcludesRoaming() {
        assertFalse(travelNetworkAllowed(false, true, true, true, true))
        assertTrue(travelNetworkAllowed(true, true, true, true, false))
        assertFalse(travelNetworkAllowed(true, true, false, true, false))
        assertFalse(travelNetworkAllowed(true, false, true, true, false))
        assertFalse(travelNetworkAllowed(true, false, false, false, true))
        assertTrue(travelNetworkAllowed(true, false, false, true, true))
    }
}
