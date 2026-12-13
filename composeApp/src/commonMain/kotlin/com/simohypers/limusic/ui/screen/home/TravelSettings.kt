package com.simohypers.limusic.ui.screen.home

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.simohypers.limusic.domain.manager.displayState
import com.simohypers.limusic.domain.manager.fraction
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.simohypers.limusic.domain.manager.TravelMode
import com.simohypers.limusic.domain.manager.TravelOptions
import com.simohypers.limusic.domain.manager.TravelState
import com.simohypers.limusic.ui.component.SettingItem
import com.simohypers.limusic.viewModel.SettingAlertState
import com.simohypers.limusic.viewModel.SettingsViewModel
import limusic.composeapp.generated.resources.*
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun TravelSettings(viewModel: SettingsViewModel, remote: Boolean) {
    val options by viewModel.travelOptions.collectAsStateWithLifecycle(TravelOptions())
    val reserve by TravelMode.reserve.collectAsStateWithLifecycle()
    val cars by TravelMode.carSessions.collectAsStateWithLifecycle()
    val state = options.displayState(cars > 0, remote, reserve)
    val measured = reserve?.takeIf { state?.hasEstimate == true }
    val status = stringResource(
        when (state) {
            TravelState.READY -> Res.string.travel_ready
            TravelState.FILLING -> Res.string.travel_filling
            TravelState.OFFLINE -> Res.string.travel_offline
            TravelState.NETWORK_LIMIT -> Res.string.travel_network
            TravelState.STORAGE_LIMIT -> Res.string.travel_storage
            TravelState.WAITING -> Res.string.travel_wait
            TravelState.PAUSED -> Res.string.travel_paused
            TravelState.REMOTE -> Res.string.travel_remote
            TravelState.FOLLOWING -> Res.string.travel_following
            null -> when {
                !options.enabled -> Res.string.travel_hint
                options.auto && cars == 0 -> Res.string.travel_wait_car
                else -> Res.string.travel_no_queue
            }
        },
    )
    val hint = if (measured == null) status else {
        val time = stringResource(Res.string.travel_elapsed, measured.seconds / 60, measured.seconds % 60, options.minutes)
        "$time\n$status"
    }
    SettingItem(
        title = stringResource(Res.string.travel_preload),
        subtitle = hint,
        otherView = if (measured == null) null else {
            {
                LinearProgressIndicator(
                    progress = { measured.fraction(options.minutes) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        switch = options.enabled to { viewModel.setTravelOption(TravelOptions.ENABLE, it.toString()) },
    )
    if (!options.enabled) return
    val title = stringResource(Res.string.travel_target)
    val confirm = stringResource(Res.string.change)
    val cancel = stringResource(Res.string.cancel)
    SettingItem(
        title = title,
        subtitle = stringResource(Res.string.travel_limits),
        smallSubtitle = true,
        value = "${options.minutes} min",
        navigates = true,
        onClick = {
            viewModel.setAlertData(
                SettingAlertState(
                    title = title,
                    selectOne = SettingAlertState.SelectData(TravelOptions.durations.map { (it == options.minutes) to "$it min" }),
                    confirm = confirm to { state ->
                        val choice = state.selectOne?.getSelected()?.substringBefore(" ")?.toIntOrNull()
                        if (choice in TravelOptions.durations) viewModel.setTravelOption(TravelOptions.MINUTES, choice.toString())
                    },
                    dismiss = cancel,
                ),
            )
        },
    )
    SettingItem(
        title = stringResource(Res.string.travel_auto),
        switch = options.auto to { viewModel.setTravelOption(TravelOptions.AUTO, it.toString()) },
    )
    SettingItem(
        title = stringResource(Res.string.travel_mobile),
        subtitle = stringResource(Res.string.travel_mobile_hint),
        switch = options.mobile to { viewModel.setTravelOption(TravelOptions.MOBILE, it.toString()) },
    )
    SettingItem(
        title = stringResource(Res.string.travel_skip),
        subtitle = stringResource(Res.string.travel_skip_hint),
        switch = options.skip to { viewModel.setTravelOption(TravelOptions.SKIP, it.toString()) },
    )
}
