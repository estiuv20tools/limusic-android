package com.simohypers.limusic.media3.service

import android.app.Activity
import androidx.media3.datasource.cache.SimpleCache
import com.simohypers.limusic.common.Config
import com.simohypers.limusic.domain.manager.DataStoreManager
import com.simohypers.limusic.media3.service.download.DownloadUtils
import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import com.simohypers.limusic.common.MEDIA_NOTIFICATION
import com.simohypers.limusic.domain.mediaservice.handler.MediaPlayerHandler
import com.simohypers.limusic.logger.Logger
import com.simohypers.limusic.media3.R
import com.simohypers.limusic.media3.dlna.DlnaController
import com.simohypers.limusic.media3.extension.toCommandButton
import com.simohypers.limusic.media3.utils.CoilBitmapLoader
import com.simohypers.limusic.media3.utils.sizeLimitedForSession
import com.simohypers.limusic.domain.data.player.GenericCommandButton
import com.simohypers.limusic.domain.repository.DeviceLinkRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject
import org.koin.core.qualifier.named
import kotlin.system.exitProcess

@UnstableApi
internal class SimpleMediaService :
    MediaLibraryService(),
    KoinComponent {
    // Session-level player from DI: the ForwardingPlayer wrapped with Cast support in the
    // full build (plain ForwardingPlayer in the FOSS build).
    private val player: Player by inject<Player>(qualifier = named(com.simohypers.limusic.common.Config.MAIN_PLAYER))
    private val coilBitmapLoader: CoilBitmapLoader by inject<CoilBitmapLoader>()

    private var mediaSession: MediaLibrarySession? = null

    private val simpleMediaSessionCallback: MediaLibrarySession.Callback by inject<MediaLibrarySession.Callback>()

    private val simpleMediaServiceHandler: MediaPlayerHandler by inject<MediaPlayerHandler>()

    private val deviceLink: DeviceLinkRepository by inject<DeviceLinkRepository>()
    private val travelCache: SimpleCache by inject(named(Config.PLAYER_CACHE))
    private val savedCache: SimpleCache by inject(named(Config.DOWNLOAD_CACHE))
    private val travelAudio: DownloadUtils by inject()
    private val travelStore: DataStoreManager by inject()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // The phone's own player's buttons, kept for when the session is its again.
    private var localButtons: List<GenericCommandButton> = emptyList()
    private var shownButtons: List<GenericCommandButton>? = null
    private var controlling = false

    /** The session's player while this phone controls a linked computer (see [LinkSessionPlayer]). */
    private val linkPlayer by lazy { LinkSessionPlayer(mainLooper, deviceLink) { getString(R.string.link_playing_on, it) } }

    private val binder = MusicBinder()

    inner class MusicBinder : Binder() {
        val service: SimpleMediaService
            get() = this@SimpleMediaService

        fun setActivitySession(
            context: Context,
            activity: Class<out Activity>,
        ) {
            mediaSession?.setSessionActivity(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, activity),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
        }
    }

    // Expose the full queue and route volume keys to the active DLNA speaker in the lab apps.
    private val localSessionPlayer: Player by lazy {
        if (packageName == "com.limusic.android.queuelab" || DlnaController.isEnabled(this)) {
            QueueSessionPlayer(player, simpleMediaServiceHandler, serviceScope)
        } else {
            player
        }
    }

    override fun onBind(intent: Intent?): IBinder {
        Logger.d("Service", "Simple Media Service Bound")
        return super.onBind(intent) ?: binder
    }

    @UnstableApi
    override fun onCreate() {
        super.onCreate()
        Logger.d("Service", "Simple Media Service Created")
        serviceScope.launch {
            TravelPreloadManager(
                this@SimpleMediaService, simpleMediaServiceHandler, player, travelCache, savedCache,
                travelAudio, travelStore,
            ) { controlling || DlnaController.player?.device != null }.run()
        }

        setMediaNotificationProvider(
            DefaultMediaNotificationProvider(
                this,
                { MEDIA_NOTIFICATION.NOTIFICATION_ID },
                MEDIA_NOTIFICATION.NOTIFICATION_CHANNEL_ID,
                R.string.notification_channel_name,
            ).apply {
                setSmallIcon(R.drawable.mono)
            },
        )
        // ponytail: installs from before 2026-10-30 still have the playback channel under its old id;
        // dropping it leaves one channel in Android's notification settings. Remove once testers have updated.
        getSystemService(NotificationManager::class.java)?.deleteNotificationChannel("SimpMusic Playback Notification ID")

        if (mediaSession == null) {
            mediaSession =
                provideMediaLibrarySession(
                    this,
                    localSessionPlayer,
                    simpleMediaSessionCallback,
                )
        }

        simpleMediaServiceHandler.onUpdateNotification = { list ->
            localButtons = list
            if (!controlling) showButtons(list)
        }

        // Spotify Connect style: while the computer plays for this phone, the notification, lock
        // screen, headset buttons and volume keys are its remote. Swapping the session's player is
        // all it takes; the local player stays as it was, paused.
        serviceScope.launch {
            // The app's handler is the remote-aware one: while remote, its like, shuffle and
            // repeat are the computer's.
            combine(deviceLink.link, simpleMediaServiceHandler.controlState) { link, control -> link to control }.collect { (link, control) ->
                linkPlayer.update(link)
                controlling = link.controlling
                val wanted = if (link.controlling) linkPlayer else localSessionPlayer
                mediaSession?.let { if (it.player !== wanted) it.player = wanted }
                // No Radio while remote: it would start one on this phone.
                showButtons(
                    if (link.controlling) {
                        listOf(
                            GenericCommandButton.Like(control.isLiked),
                            GenericCommandButton.Shuffle(isShuffled = control.isShuffle),
                            GenericCommandButton.Repeat(repeatState = control.repeatState),
                        )
                    } else {
                        localButtons
                    },
                )
            }
        }

        val sessionToken = SessionToken(this, ComponentName(this, SimpleMediaService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({ controllerFuture.get() }, MoreExecutors.directExecutor())
    }

    /** The notification's own buttons (like, shuffle, repeat, radio), when they changed. */
    private fun showButtons(list: List<GenericCommandButton>) {
        if (list == shownButtons) return
        shownButtons = list
        mediaSession?.setMediaButtonPreferences(list.map { it.toCommandButton(this) })
    }

    @UnstableApi
    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        Logger.d("Service", "Simple Media Service Received Action: ${intent?.action}")
        return super.onStartCommand(intent, flags, startId)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = mediaSession

    @UnstableApi
    override fun onUpdateNotification(
        session: MediaSession,
        startInForegroundRequired: Boolean,
    ) {
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    @UnstableApi
    fun release() {
        Logger.d("Service", "Starting release process")
        runBlocking {
            try {
                // Release MediaSession (don't release player - CrossfadeExoPlayerAdapter manages it)
                mediaSession?.run {
                    // This phone's player, never the session's: that may be the computer's remote,
                    // and closing the app on the phone must not pause the computer.
                    this@SimpleMediaService.player.pause()
                    this@SimpleMediaService.player.playWhenReady = false
                    // Don't call this.player.release() - CrossfadeExoPlayerAdapter manages player lifecycle
                    this.release()
                }
                // Release handler (contains coroutines and jobs, which also releases the adapter)
                simpleMediaServiceHandler.release()
                mediaSession = null
                Logger.d("Service", "Simple Media Service Released")
            } catch (e: Exception) {
                Logger.e("Service", "Error during release")
            }
        }
    }

    @UnstableApi
    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
        Logger.d("Service", "Simple Media Service Destroyed")
        if (simpleMediaServiceHandler.shouldReleaseOnTaskRemoved()) {
            release()
        }
    }

    override fun onTrimMemory(level: Int) {
        Logger.d("Service", "Simple Media Service Trim Memory Level: $level")
        simpleMediaServiceHandler.mayBeSaveRecentSong()
    }

    @UnstableApi
    override fun onTaskRemoved(rootIntent: Intent?) {
        Logger.d("Service", "Simple Media Service Task Removed")
        if (simpleMediaServiceHandler.shouldReleaseOnTaskRemoved()) {
            release()
            super.onTaskRemoved(rootIntent)
            exitProcess(0)
        }
    }

    // Can't inject by Koin because it depend on service
    @UnstableApi
    private fun provideMediaLibrarySession(
        service: MediaLibraryService,
        player: Player,
        callback: MediaLibrarySession.Callback,
    ): MediaLibrarySession =
        MediaLibrarySession
            .Builder(
                service,
                player,
                callback,
            ).setId(this.javaClass.name)
            // Capped at the platform's own artwork limit so the framework never rescales the shared
            // bitmap in setMetadata — see sizeLimitedForSession (#2500). Falls back to the plain
            // loader if the limit cannot be read.
            .setBitmapLoader(sizeLimitedForSession(service, coilBitmapLoader))
            // Tapping the media notification opens whatever the session activity points at, and the
            // only other place that sets it is MainActivity's bind. A service started without that
            // bind — a headset/Bluetooth play, Android Auto, a widget, a restart after the process
            // was killed — would otherwise post a notification that opens nothing. The launcher
            // activity is resolved at runtime, so this module never has to name MainActivity.
            .apply {
                service.packageManager.getLaunchIntentForPackage(service.packageName)?.let { launch ->
                    setSessionActivity(
                        PendingIntent.getActivity(service, 0, launch, PendingIntent.FLAG_IMMUTABLE),
                    )
                }
            }
            .build()

    private fun isAppInForeground(): Boolean {
        val appProcessInfo = RunningAppProcessInfo()
        ActivityManager.getMyMemoryState(appProcessInfo)
        return appProcessInfo.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND
    }
}