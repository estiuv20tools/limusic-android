package com.simohypers.limusic.domain.data.player

/**
 * Generic Cast (Google Cast) state wrapper (no Cast SDK dependencies)
 */
data class GenericCastState(
    val isRemote: Boolean = false,
    val deviceName: String? = null,
    /** What the receiver was given for the current track, e.g. "AAC 129 kbps". */
    val quality: String? = null,
) {
    companion object {
        val NOT_CASTING = GenericCastState()
    }
}
