package com.simohypers.limusic.ui.screen.home

import androidx.compose.runtime.Composable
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
internal fun TravelSettings(viewModel: SettingsViewModel) {
    val options by viewModel.travelOptions.collectAsStateWithLifecycle(TravelOptions())
    val reserve by TravelMode.reserve.collectAsStateWithLifecycle()
    val cars by TravelMode.carSessions.collectAsStateWithLifecycle()
    val active = reserve
    val hint = when {
        options.enabled && options.auto && cars == 0 -> stringResource(Res.string.travel_wait_car)
        active == null || !options.enabled -> stringResource(Res.string.travel_hint)
        else -> {
            val status = when (active.state) {
                TravelState.READY -> Res.string.travel_ready
                TravelState.FILLING -> Res.string.travel_filling
                TravelState.OFFLINE -> Res.string.travel_offline
                TravelState.NETWORK_LIMIT -> Res.string.travel_network
                TravelState.STORAGE_LIMIT -> Res.string.travel_storage
                TravelState.WAITING -> Res.string.travel_wait
            }
            stringResource(Res.string.travel_progress, active.seconds / 60, stringResource(status))
        }
    }
    SettingItem(
        title = stringResource(Res.string.travel_mode),
        subtitle = hint,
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
