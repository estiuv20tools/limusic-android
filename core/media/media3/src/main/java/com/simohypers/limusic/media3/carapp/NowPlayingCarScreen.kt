package com.simohypers.limusic.media3.carapp

import androidx.car.app.CarContext
import com.simohypers.limusic.domain.manager.TravelMode
import com.simohypers.limusic.domain.manager.TravelState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.car.app.Screen
import androidx.car.app.media.model.MediaPlaybackTemplate
import androidx.car.app.model.Action
import androidx.car.app.model.CarIcon
import androidx.car.app.model.Header
import androidx.car.app.model.Template
import androidx.core.graphics.drawable.IconCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.media3.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Now-playing screen for Android Auto. The host renders artwork, seek bar and
 * transport controls from the MediaSession token registered by
 * [LimusicCarSession]; the app only owns the header — queue name as title
 * plus invitation and queue buttons, which the classic media surface never allowed us to
 * customize.
 */
internal class NowPlayingCarScreen(
    carContext: CarContext,
) : Screen(carContext),
    KoinComponent {
    private val handler: MediaPlayerHandler by inject()
    private val screenScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    init {
        lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onDestroy(owner: LifecycleOwner) {
                    screenScope.cancel()
                }
            },
        )
        screenScope.launch {
            handler.queueData.collect { invalidate() }
        }
        screenScope.launch {
            TravelMode.reserve.map { it?.let { r -> r.seconds / 60 to r.state } }
                .distinctUntilChanged().collect { invalidate() }
        }
    }

    override fun onGetTemplate(): Template {
        val queueTitle =
            handler.queueData.value
                ?.data
                ?.playlistName
                ?.takeIf { it.isNotBlank() }
        val travel = TravelMode.reserve.value?.let {
            val status = when (it.state) {
                TravelState.REMOTE, TravelState.FOLLOWING -> return@let null
                TravelState.PAUSED -> R.string.travel_paused
                TravelState.READY -> R.string.travel_ready
                TravelState.FILLING -> R.string.travel_filling
                TravelState.OFFLINE -> R.string.travel_offline
                TravelState.NETWORK_LIMIT -> R.string.travel_network
                TravelState.STORAGE_LIMIT -> R.string.travel_storage
                TravelState.WAITING -> R.string.travel_wait
            }
            carContext.getString(R.string.travel_progress, it.seconds / 60, carContext.getString(status))
        }
        return MediaPlaybackTemplate
            .Builder()
            .setHeader(
                Header
                    .Builder()
                    .setTitle(travel ?: queueTitle ?: "Queue")
                    .addEndHeaderAction(
                        Action.Builder()
                            .setIcon(CarIcon.Builder(IconCompat.createWithResource(carContext, R.drawable.ic_car_room)).build())
                            .setOnClickListener { screenManager.push(InPersonCarScreen(carContext)) }
                            .build(),
                    )
                    .addEndHeaderAction(
                        Action
                            .Builder()
                            .setIcon(
                                CarIcon
                                    .Builder(
                                        IconCompat.createWithResource(carContext, R.drawable.ic_car_queue_music),
                                    ).build(),
                            ).setOnClickListener {
                                screenManager.push(QueueCarScreen(carContext))
                            }.build(),
                    ).build(),
            ).build()
    }
}