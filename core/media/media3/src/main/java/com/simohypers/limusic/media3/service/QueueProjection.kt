package com.simohypers.limusic.media3.service

/** Keep the exact occurrence of a repeated song, even when shuffle reorders the queue. */
internal class QueueProjection private constructor(private val ids: List<String>, val current: Int) {
    fun matches(index: Int, live: List<String>): Boolean = index in ids.indices && ids == live

    companion object {
        fun create(ids: List<String>, current: Int, playingId: String): QueueProjection? {
            if (playingId.isBlank() || ids.getOrNull(current) != playingId) return null
            return QueueProjection(ids, current)
        }
    }
}
