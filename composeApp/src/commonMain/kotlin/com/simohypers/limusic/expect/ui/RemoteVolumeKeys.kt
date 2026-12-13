package com.simohypers.limusic.expect.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color

/**
 * While playback is on a network speaker, makes the volume keys drive that speaker and shows its
 * level. Call once inside every window that should react: a sheet is a window of its own.
 */
@Composable
expect fun RemoteVolumeKeys()

/** A volume slider for the network speaker in use; draws nothing while there is none. */
@Composable
expect fun RemoteVolumeSlider(
    color: Color,
    modifier: Modifier = Modifier,
)
