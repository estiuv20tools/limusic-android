package com.simohypers.limusic.media3.service

internal data class TravelTrack(val id: String, val seconds: Int, val complete: Boolean)
internal data class TravelPlan(val seconds: Int, val next: String?, val fallback: Int?)

/** The reserve is the uninterrupted playable prefix, including the remainder of the current track. */
internal fun planTravel(
    tracks: List<TravelTrack>,
    target: Int,
    deferred: Set<String>,
    skip: Boolean,
): TravelPlan {
    var ready = 0
    var horizon = 0
    var next: String? = null
    var fallback: Int? = null
    var gap = false
    for ((index, track) in tracks.withIndex()) {
        val seconds = track.seconds.coerceAtLeast(0)
        if (track.complete) {
            if (index > 0 && fallback == null) fallback = index
            if (!gap && seconds > 0) ready += seconds
        } else {
            if (next == null && horizon < target && track.id !in deferred) next = track.id
            if (!skip || index == 0) gap = true
        }
        if (seconds == 0) gap = true
        horizon += seconds.takeIf { it > 0 } ?: 240
    }
    return TravelPlan(ready, next, fallback)
}

internal fun travelNetworkAllowed(
    validated: Boolean, wifi: Boolean, unmetered: Boolean, nonRoaming: Boolean, mobile: Boolean,
) = validated && ((wifi && unmetered) || (mobile && nonRoaming))

/** A user pause, a changed song or a recovered network restarts the grace period. */
internal class TravelStall {
    private var track: Pair<Int, String>? = null
    private var since = 0L

    fun shouldSkip(candidate: Pair<Int, String>?, now: Long): Boolean {
        if (candidate == null || candidate != track) {
            track = candidate
            since = now
            return false
        }
        if (now - since < 8_000) return false
        track = null
        return true
    }
}
