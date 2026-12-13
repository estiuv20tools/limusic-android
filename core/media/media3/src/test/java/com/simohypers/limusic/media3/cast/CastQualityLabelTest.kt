package com.simohypers.limusic.media3.cast

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CastQualityLabelTest {
    @Test
    fun namesTheCodecAndRoundsTheBitrate() {
        assertEquals("Opus 138 kbps", castQualityLabel("opus", 138_348))
        assertEquals("AAC 256 kbps", castQualityLabel("mp4a.40.2", 255_600))
    }

    @Test
    fun keepsOnlyTheKnownPart() {
        assertEquals("130 kbps", castQualityLabel(null, 130_000))
        assertEquals("Opus", castQualityLabel("opus", null))
        assertNull(castQualityLabel(null, 0))
    }
}
