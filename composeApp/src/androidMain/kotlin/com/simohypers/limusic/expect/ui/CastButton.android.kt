package com.simohypers.limusic.expect.ui

import com.simohypers.limusic.media3.dlna.DlnaKind
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.media3.common.util.UnstableApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.simohypers.limusic.cast.CastIconButton
import com.simohypers.limusic.cast.isCastAvailable
import com.simohypers.limusic.cast.rememberCastRoutes
import com.simohypers.limusic.cast.selectCastRoute
import com.simohypers.limusic.cast.stopCasting
import com.simohypers.limusic.media3.dlna.DlnaController

@Composable
actual fun PlatformCastButton(
    modifier: Modifier,
    tint: Color,
) {
    CastIconButton(modifier = modifier, tint = tint)
}

actual fun isPlatformCastAvailable(): Boolean = isCastAvailable()

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
actual fun rememberCastReceivers(discover: Boolean): CastReceivers {
    val context = LocalContext.current
    val routes = rememberCastRoutes(discover)
    val dlna = DlnaController.isEnabled(context)
    LaunchedEffect(dlna, discover) { if (dlna && discover) DlnaController.discover() }
    val devices by DlnaController.devices.collectAsState()
    val connectedDlna by DlnaController.connectedId.collectAsState()
    val cast = routes.map { CastReceiver(id = it.id, name = it.name, isConnected = it.isSelected, protocol = "Google Cast") }
    val renderers =
        if (dlna) {
            devices.map {
                CastReceiver(
                    id = DLNA_PREFIX + it.id,
                    name = it.name,
                    isConnected = it.id == connectedDlna,
                    protocol = "DLNA",
                    kind = it.kind.receiverKind(),
                )
            }
        } else {
            emptyList()
        }
    return CastReceivers(
        receivers = cast + renderers,
        connect = { id ->
            if (id.startsWith(DLNA_PREFIX)) {
                val casting = routes.any { it.isSelected }
                if (casting) stopCasting(context)
                DlnaController.connect(id.removePrefix(DLNA_PREFIX), delayMs = if (casting) 2_000 else 0)
            } else {
                DlnaController.disconnect(stopRenderer = false)
                selectCastRoute(context, id)
            }
        },
        disconnect = {
            if (connectedDlna != null) DlnaController.disconnect() else stopCasting(context)
        },
    )
}

private const val DLNA_PREFIX = "dlna:"

private fun DlnaKind.receiverKind(): ReceiverKind =
    when (this) {
        DlnaKind.SPEAKER -> ReceiverKind.SPEAKER
        DlnaKind.TV -> ReceiverKind.TV
        DlnaKind.STREAMER -> ReceiverKind.STREAMER
    }

@Composable
actual fun connectedReceiverKind(): ReceiverKind? {
    val devices by DlnaController.devices.collectAsState()
    val connected by DlnaController.connectedId.collectAsState()
    return devices.firstOrNull { it.id == connected }?.kind?.receiverKind()
}
