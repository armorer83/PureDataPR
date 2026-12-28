package ru.puredata.tonedetector

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat

/**
 * Foreground Service движка: микрофон, воспроизведение WAV, Audio Focus.
 */
class PdEngineService : Service() {

    companion object {
        const val CHANNEL_ID = "pd_engine"
        const val NOTIFICATION_ID = 33
        const val ACTION_SHOW_FOREGROUND = "ru.puredata.tonedetector.SHOW_FOREGROUND"
        const val ACTION_HIDE_FOREGROUND = "ru.puredata.tonedetector.HIDE_FOREGROUND"
        const val ACTION_NOTIFICATION_DISMISSED = "ru.puredata.tonedetector.NOTIFICATION_DISMISSED"
        private const val TAG = "PdEngineService"
    }

    private lateinit var audioManager: AudioManager
    private var focusRequest: AudioFocusRequest? = null

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS, AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                PdBridge.setAudioPaused(true, this)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                PdBridge.setAudioPaused(true, this)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                PdBridge.setAudioPaused(false, this)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager
        createChannel()
        requestFocus()
        Thread {
            try {
                PdBridge.start(this)
            } catch (e: Exception) {
                Log.e(TAG, "Старт Pd не удался", e)
            }
        }.start()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {

        if (intent?.action == ACTION_NOTIFICATION_DISMISSED) {
            PdBridge.setAnalysisEnabled(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            PdBridge.stop()
            Log.i(TAG, "Уведомление смахнуто: анализ выключен, приложение закрывается")
            MainActivity.closeApp(this)
            stopSelf()
            return START_NOT_STICKY
        }

        val showForeground = intent?.action == ACTION_SHOW_FOREGROUND || PdBridge.analysisEnabled
        if (showForeground) {
            startInForeground()
        } else {
            hideForegroundNotification()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        abandonFocus()
        PdBridge.stop()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * Создаёт канал уведомления foreground service.
     */
    private fun createChannel() {

        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel),
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)
    }

    /**
     * Снимает foreground-уведомление, служба движка при этом остаётся запущенной.
     */
    private fun hideForegroundNotification() {

        stopForeground(STOP_FOREGROUND_REMOVE)
        Log.i(TAG, "Foreground-уведомление снято: анализ выключен")
    }

    /**
     * Поднимает сервис в foreground с типом microphone|mediaPlayback.
     */
    private fun startInForeground() {

        val launch = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        val dismissed = PendingIntent.getService(
            this,
            1,
            Intent(this, PdEngineService::class.java).setAction(ACTION_NOTIFICATION_DISMISSED),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(launch)
            .setDeleteIntent(dismissed)
            .setOngoing(false)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
        Log.i(TAG, "Foreground-уведомление показано: анализ включён")
    }

    /**
     * Запрашивает Audio Focus для записи и воспроизведения.
     */
    private fun requestFocus() {

        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setOnAudioFocusChangeListener(focusListener)
            .build()
        focusRequest = request
        audioManager.requestAudioFocus(request)
    }

    /**
     * Возвращает Audio Focus системе.
     */
    private fun abandonFocus() {

        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
        focusRequest = null
    }
}
