package com.simohypers.limusic.expect.ui

import kotlin.math.roundToInt
import com.simohypers.limusic.ui.icon.Speaker
import com.simohypers.limusic.cast.setCastVolume
import com.simohypers.limusic.cast.castVolume
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.collectAsState
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.KeyEvent
import android.view.Window
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.media3.common.util.UnstableApi
import com.simohypers.limusic.cast.isCastVolumeAvailable
import com.simohypers.limusic.cast.stepCastVolume
import com.simohypers.limusic.media3.dlna.DlnaController
import com.simohypers.limusic.ui.icon.LimusicIcons
import com.simohypers.limusic.ui.icon.MusicCast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
@Composable
actual fun RemoteVolumeKeys() {
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var level by remember { mutableStateOf<Pair<String, Float>?>(null) }
    var presses by remember { mutableIntStateOf(0) }
    val window =
        remember(view) {
            generateSequence(view as Any?) { (it as? android.view.View)?.parent }
                .filterIsInstance<DialogWindowProvider>()
                .firstOrNull()
                ?.window ?: context.findActivity()?.window
        }

    DisposableEffect(window) {
        val original = window?.callback
        val wrapper =
            original?.let {
                object : Window.Callback by it {
                    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                        val direction =
                            when (event.keyCode) {
                                KeyEvent.KEYCODE_VOLUME_UP -> 1
                                KeyEvent.KEYCODE_VOLUME_DOWN -> -1
                                else -> 0
                            }
                        val dlna = DlnaController.connectedId.value != null
                        if (direction == 0 || (!dlna && !isCastVolumeAvailable(context))) return it.dispatchKeyEvent(event)
                        if (event.action == KeyEvent.ACTION_DOWN) {
                            scope.launch {
                                val next =
                                    if (dlna) {
                                        DlnaController.stepVolume(direction * DlnaController.VOLUME_STEP)?.let { (name, v) -> name to v / 100f }
                                    } else {
                                        stepCastVolume(context, direction)
                                    }
                                if (next != null) {
                                    level = next
                                    presses++
                                }
                            }
                        }
                        return true
                    }
                }
            }
        if (wrapper != null) window.callback = wrapper
        onDispose { if (wrapper != null && window.callback === wrapper) window.callback = original }
    }

    LaunchedEffect(presses) {
        delay(1500)
        level = null
    }

    level?.let { (name, fraction) ->
        Popup(alignment = Alignment.Center, properties = PopupProperties(focusable = false)) {
            Column(
                modifier =
                    Modifier
                        .width(220.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.Black.copy(alpha = 0.85f))
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(LimusicIcons.MusicCast, contentDescription = null, tint = Color.White, modifier = Modifier.size(48.dp))
                Text(
                    name,
                    color = Color.White,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                LinearProgressIndicator(progress = { fraction }, color = Color.White, trackColor = Color.White.copy(alpha = 0.25f))
            }
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
actual fun RemoteVolumeSlider(
    color: Color,
    modifier: Modifier,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val dlna = DlnaController.connectedId.collectAsState().value
    val dlnaLevel by DlnaController.volumeLevel.collectAsState()
    var castLevel by remember { mutableStateOf<Float?>(null) }
    var dragged by remember { mutableStateOf<Float?>(null) }

    LaunchedEffect(dlna) {
        if (dlna != null) {
            DlnaController.refreshVolume()
        } else {
            // The receiver's level also moves from its own buttons and other apps.
            while (true) {
                castLevel = castVolume(context)
                delay(500)
            }
        }
    }

    val level = if (dlna != null) dlnaLevel?.let { it / 100f } else castLevel
    if (level == null) return
    val shown = dragged ?: level
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Icon(LimusicIcons.Speaker, contentDescription = null, tint = color, modifier = Modifier.size(24.dp))
        Slider(
            value = shown,
            onValueChange = { dragged = it },
            onValueChangeFinished = {
                val target = dragged ?: return@Slider
                if (dlna != null) {
                    scope.launch {
                        DlnaController.setVolume((target * 100).roundToInt())
                        dragged = null
                    }
                } else {
                    setCastVolume(context, target)
                    castLevel = target
                    dragged = null
                }
            },
            colors = SliderDefaults.colors(thumbColor = color, activeTrackColor = color, inactiveTrackColor = color.copy(alpha = 0.25f)),
            modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
        )
        Text("${(shown * 100).roundToInt()}", color = color, style = MaterialTheme.typography.bodyMedium)
    }
}

private tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
