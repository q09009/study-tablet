package com.q09009.studytablet.ambient

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.q09009.studytablet.MainActivity
import com.q09009.studytablet.StudyApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps ambient sound playing in the background, with a notification to stop it. */
class AmbientService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var receiverRegistered = false

    // Headphones unplugged: stop instead of suddenly playing through the speaker.
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) AmbientPlayer.stop()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            AmbientPlayer.sounds.collect { s ->
                if (AmbientPlayer.playing.value && hasNotificationPermission()) {
                    @Suppress("MissingPermission")
                    NotificationManagerCompat.from(this@AmbientService).notify(NOTIFICATION_ID, notification(s))
                }
            }
        }
    }

    private fun hasNotificationPermission() = NotificationManagerCompat.from(this).areNotificationsEnabled()

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                ServiceCompat.startForeground(
                    this, NOTIFICATION_ID, notification(AmbientPlayer.sounds.value),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
                if (!receiverRegistered) {
                    ContextCompat.registerReceiver(
                        this, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    receiverRegistered = true
                }
                AmbientPlayer.onFinished = {
                    scope.launch {
                        if (!AmbientPlayer.playing.value) {
                            ServiceCompat.stopForeground(this@AmbientService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                            stopSelf()
                        }
                    }
                }
                AmbientPlayer.start()
            }
            ACTION_STOP -> {
                AmbientPlayer.stop()
                if (!AmbientPlayer.playing.value) stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        AmbientPlayer.stop()
        if (receiverRegistered) unregisterReceiver(noisy)
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(sounds: Set<Ambient>): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 2, Intent(this, AmbientService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, StudyApp.AMBIENT_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("백색 소음 재생 중")
            .setContentText(sounds.joinToString(" · ") { it.label })
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "정지", stop)
            .build()
    }

    companion object {
        private const val ACTION_START = "start"
        private const val ACTION_STOP = "stop"
        private const val NOTIFICATION_ID = 43

        fun start(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, AmbientService::class.java).setAction(ACTION_START),
            )
        }

        fun stop() = AmbientPlayer.stop()
    }
}
