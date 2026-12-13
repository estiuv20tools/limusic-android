package com.simohypers.limusic.ui.component

import com.simohypers.limusic.expect.ui.icon
import com.simohypers.limusic.expect.ui.connectedReceiverKind
import com.simohypers.limusic.ui.screen.player.content.immersive.AudioOutputSheetHost
import com.simohypers.limusic.ui.theme.typo
import com.simohypers.limusic.ui.icon.Speaker
import com.simohypers.limusic.domain.data.player.GenericCastState
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simohypers.limusic.domain.data.model.listentogether.LinkedDevice
import com.simohypers.limusic.domain.repository.DeviceLinkRepository
import com.simohypers.limusic.ui.icon.Computer
import com.simohypers.limusic.ui.icon.LimusicIcons
import org.jetbrains.compose.resources.stringResource
import org.koin.compose.koinInject
import limusic.composeapp.generated.resources.Res
import limusic.composeapp.generated.resources.link_paused_on
import limusic.composeapp.generated.resources.link_playing_on

/** The linked device the app's player is the remote for, or null while it is this phone's own. */
@Composable
fun rememberRemoteDevice(): LinkedDevice? {
    val link by koinInject<DeviceLinkRepository>().link.collectAsStateWithLifecycle()
    return link.player?.takeIf { link.controlling }
}

/** "Playing on <device>" in the accent colour, where the player names the device it controls. */
@Composable
fun PlayingOnLabel(
    device: LinkedDevice,
    playing: Boolean,
    style: TextStyle,
    modifier: Modifier = Modifier,
) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Icon(LimusicIcons.Computer, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(5.dp))
        Text(
            text = stringResource(if (playing) Res.string.link_playing_on else Res.string.link_paused_on, device.name),
            style = style,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The quality sent and the speaker it went to, above the title; the speaker chip opens the outputs. */
@Composable
fun RemoteOutputChips(
    castState: GenericCastState,
    modifier: Modifier = Modifier,
) {
    val device = castState.deviceName?.takeIf { castState.isRemote } ?: return
    var choosing by remember { mutableStateOf(false) }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        castState.quality?.let { OutputChip(it) }
        OutputChip(device, Modifier.weight(1f, fill = false).clip(RoundedCornerShape(50)).clickable { choosing = true }, speaker = true)
    }
    if (choosing) {
        AudioOutputSheetHost(castState = castState, onDismiss = { choosing = false })
    }
}

@Composable
private fun OutputChip(
    text: String,
    modifier: Modifier = Modifier,
    speaker: Boolean = false,
) {
    val color = MaterialTheme.colorScheme.onBackground
    Row(
        modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.10f))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (speaker) {
            Icon(connectedReceiverKind().icon, contentDescription = null, tint = color, modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, style = typo().bodySmall, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
