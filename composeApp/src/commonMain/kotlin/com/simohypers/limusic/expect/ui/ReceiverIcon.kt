package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import com.simohypers.limusic.ui.icon.LimusicIcons
import com.simohypers.limusic.ui.icon.MusicCast
import com.simohypers.limusic.ui.icon.Speaker
import com.simohypers.limusic.ui.icon.Streamer
import com.simohypers.limusic.ui.icon.Tv

val ReceiverKind?.icon: ImageVector
    get() =
        when (this) {
            ReceiverKind.SPEAKER -> LimusicIcons.Speaker
            ReceiverKind.TV -> LimusicIcons.Tv
            ReceiverKind.STREAMER -> LimusicIcons.Streamer
            null -> LimusicIcons.MusicCast
        }

/** The kind of the DLNA renderer in use; null for a Cast receiver or none. */
@Composable
expect fun connectedReceiverKind(): ReceiverKind?
