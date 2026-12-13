package com.simohypers.limusic.domain.manager

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

data class TravelOptions(
    val enabled: Boolean = false,
    val auto: Boolean = false,
    val minutes: Int = 30,
    val mobile: Boolean = false,
    val skip: Boolean = true,
) {
    fun active(projected: Boolean) = enabled && (!auto || projected)

    companion object {
        const val ENABLE = "travel.enabled"
        const val AUTO = "travel.autoOnly"
        const val MINUTES = "travel.minutes"
        const val MOBILE = "travel.mobile"
        const val SKIP = "travel.skip"
        val durations = listOf(15, 30, 60, 90, 120)

        fun observe(store: DataStoreManager) = combine(
            store.getString(ENABLE), store.getString(AUTO), store.getString(MINUTES),
            store.getString(MOBILE), store.getString(SKIP),
        ) { enabled, auto, minutes, mobile, skip ->
            TravelOptions(
                enabled == "true", auto == "true",
                minutes?.toIntOrNull()?.takeIf { it in durations } ?: 30,
                mobile == "true", skip != "false",
            )
        }.distinctUntilChanged()
    }
}

data class TravelReserve(val seconds: Int, val targetMinutes: Int, val state: TravelState)

enum class TravelState {
    READY, FILLING, OFFLINE, NETWORK_LIMIT, STORAGE_LIMIT, WAITING, PAUSED, REMOTE, FOLLOWING;

    val hasEstimate: Boolean get() = this != REMOTE && this != FOLLOWING
}

fun TravelOptions.displayState(
    projected: Boolean,
    remote: Boolean,
    reserve: TravelReserve?,
): TravelState? = when {
    !active(projected) -> null
    remote -> TravelState.REMOTE
    else -> reserve?.state
}

fun TravelReserve.fraction(target: Int): Float =
    if (target <= 0 || !state.hasEstimate) 0f else (seconds / (60f * target)).coerceIn(0f, 1f)

object TravelMode {
    val carSessions = MutableStateFlow(0)
    val reserve = MutableStateFlow<TravelReserve?>(null)
}
