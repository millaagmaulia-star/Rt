package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import com.example.audio.AudioRoutingManager
import com.example.audio.UsbStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Foreground service hosting AudioRoutingManager, VocalDspEngine, and WindowManager Floating Equalizer.
 * Configured with mediaPlayback|microphone foregroundServiceType for Android 14 / Infinix XOS 14 stability.
 */
class FloatingEqualizerService : Service() {

    companion object {
        const val ACTION_START = "com.rsp.tikliversp.action.START_DSP"
        const val ACTION_STOP = "com.rsp.tikliversp.action.STOP_DSP"
        private const val CHANNEL_ID = "tikliversp_dsp_channel"
        private const val NOTIFICATION_ID = 4999
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var routingManager: AudioRoutingManager
    private lateinit var overlayManager: FloatingOverlayManager
    private var wakeLock: PowerManager.WakeLock? = null
    private var collectorsJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        routingManager = AudioRoutingManager.getInstance(this)
        overlayManager = FloatingOverlayManager(
            context = this,
            routingManager = routingManager,
            onRequestClose = { stopSelfSafely() },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelfSafely()
            return START_NOT_STICKY
        }

        promoteToForeground(routingManager.usbStatus.value)
        acquireWakeLock()

        if (Settings.canDrawOverlays(this)) {
            overlayManager.show()
        }

        routingManager.startAudioEngine()
        ServiceStateHolder.setServiceRunning(true)
        startStateObservers()

        return START_STICKY
    }

    private fun startStateObservers() {
        if (collectorsJob?.isActive == true) return
        collectorsJob = serviceScope.launch {
            launch {
                routingManager.usbStatus.collectLatest { status ->
                    ServiceStateHolder.setUsbStatus(status)
                    overlayManager.updateUsbStatus(status)
                    updateNotification(status)
                }
            }
            launch {
                routingManager.vuNormalized.collectLatest { vu ->
                    overlayManager.updateVuLevel(vu)
                }
            }
            launch {
                routingManager.routePromptDevice.collectLatest { summary ->
                    overlayManager.updateRoutePrompt(summary)
                }
            }
        }
    }

    private fun promoteToForeground(status: UsbStatus) {
        val notification = buildNotification(status)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(status: UsbStatus) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(status))
    }

    private fun buildNotification(status: UsbStatus): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val stopIntent = Intent(this, FloatingEqualizerService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val contentText = when (status) {
            is UsbStatus.Connected -> "${getString(R.string.notif_text_usb)} (${status.deviceName})"
            UsbStatus.InternalFallback -> getString(R.string.notif_text_internal)
        }

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_waveform_mini)
            .setContentTitle(getString(R.string.notif_title))
            .setContentText(contentText)
            .setOngoing(true)
            .setSilent(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPendingIntent)
            .addAction(0, getString(R.string.notif_action_stop), stopPendingIntent)
            .build()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.notif_channel_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "tikLIVErsp::VocalDspLock").apply {
            acquire()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    private fun stopSelfSafely() {
        collectorsJob?.cancel()
        routingManager.stopAudioEngine()
        overlayManager.hide()
        ServiceStateHolder.setServiceRunning(false)
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        collectorsJob?.cancel()
        routingManager.stopAudioEngine()
        overlayManager.hide()
        ServiceStateHolder.setServiceRunning(false)
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
