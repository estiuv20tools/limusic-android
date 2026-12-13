package com.simohypers.limusic.media3.exoplayer

import kotlinx.coroutines.delay

private const val FADE_STEP_MS = 50L

/** Times are wall-clock milliseconds, already adjusted for playback speed. */
internal fun fadeDueMs(posMs: Long, durMs: Long, configuredMs: Int): Long? {
    if (durMs <= 1_000L || posMs < 0L) return null
    val left = durMs - posMs
    val fade = minOf(configuredMs.toLong(), durMs / 2)
    return if (left <= fade) left.coerceAtLeast(0L) else null
}

/** Keep the overlap within the first half of the incoming track, when its duration is known. */
internal fun overlapMs(fadeMs: Long, durationMs: Long, speed: Float): Long =
    if (durationMs > 0) minOf(fadeMs, (durationMs / speed.coerceAtLeast(0.1f)).toLong() / 2) else fadeMs

/** Linear so the outgoing song starts fading immediately. Read the user's level at every step. */
internal suspend fun rampVolumes(
    fadeMs: Long,
    volume: () -> Float,
    applyLevels: (Float, Float) -> Unit,
) {
    val steps = (fadeMs / FADE_STEP_MS).coerceAtLeast(1L)
    for (step in 1..steps) {
        delay(FADE_STEP_MS)
        val t = step.toFloat() / steps
        val level = volume()
        applyLevels(level * (1f - t), level * t)
    }
}
