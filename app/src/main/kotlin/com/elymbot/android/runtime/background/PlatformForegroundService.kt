package com.elymbot.android.runtime.background

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.android.diagnostics.DiagnosticEventCode
import com.elymbot.android.diagnostics.DiagnosticSeverity

/** Silent foreground host for an actually active platform runtime. */
internal class PlatformForegroundService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var permissionWarningRecorded = false
    private var serviceInstanceId: Long? = null

    override fun onCreate() {
        super.onCreate()
        serviceInstanceId = platformForegroundRuntimeState.allocateServiceInstanceId()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_START) {
            stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val requestId = intent.getLongExtra(EXTRA_START_REQUEST_ID, INVALID_START_REQUEST_ID)
        return try {
            promoteForegroundBeforeStateDecision(
                promote = ::startForegroundCompat,
                decide = {
                    if (requestId == INVALID_START_REQUEST_ID) {
                        record(DiagnosticSeverity.ERROR, DiagnosticEventCode.FOREGROUND_SERVICE_START_REJECTED)
                        stopStaleStart(startId)
                    } else {
                        val instanceId = serviceInstanceId ?: error("Foreground service instance was not initialized")
                        platformForegroundRuntimeState.servicePromoted(
                            serviceInstanceId = instanceId,
                            requestId = requestId,
                            keepService = {
                                recordNotificationPermissionIfNeeded()
                                acquireWakeLock()
                            },
                            stopStaleService = {
                                releaseWakeLock()
                                stopForeground(STOP_FOREGROUND_REMOVE)
                                stopSelfResult(startId)
                            },
                        )
                    }
                },
            )
            if (requestId != INVALID_START_REQUEST_ID) notifyRuntimeStateChanged()
            START_NOT_STICKY
        } catch (_: Exception) {
            record(DiagnosticSeverity.ERROR, DiagnosticEventCode.FOREGROUND_SERVICE_START_REJECTED)
            if (requestId != INVALID_START_REQUEST_ID) {
                platformForegroundRuntimeState.startRequestFailed(requestId)
                notifyRuntimeStateChanged()
            }
            stopStaleStart(startId)
            START_NOT_STICKY
        }
    }

    override fun onDestroy() {
        releaseWakeLock()
        stopForeground(STOP_FOREGROUND_REMOVE)
        serviceInstanceId?.let { instanceId ->
            platformForegroundRuntimeState.serviceDestroyed(instanceId)
            notifyRuntimeStateChanged()
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun startForegroundCompat() {
        val notification = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                getString(R.string.elym_platform_foreground_channel_name),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = getString(R.string.elym_platform_foreground_channel_description)
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntent.getActivity(
            this,
            NOTIFICATION_REQUEST_CODE,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.icon)
            .setContentTitle(getString(R.string.elym_platform_foreground_title))
            .setContentText(getString(R.string.elym_platform_foreground_body))
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .build()
    }

    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(PowerManager::class.java) ?: return
            val lock = wakeLock ?: powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "$packageName:platform-runtime",
            ).apply {
                setReferenceCounted(false)
            }.also { wakeLock = it }
            if (!lock.isHeld) lock.acquire()
        } catch (_: SecurityException) {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let { lock ->
            if (lock.isHeld) runCatching { lock.release() }
        }
        wakeLock = null
    }

    private fun recordNotificationPermissionIfNeeded() {
        if (permissionWarningRecorded) return
        val notificationsEnabled = runCatching { NotificationManagerCompat.from(this).areNotificationsEnabled() }
            .getOrNull() ?: return
        if (notificationsEnabled) return
        permissionWarningRecorded = true
        record(DiagnosticSeverity.WARNING, DiagnosticEventCode.NOTIFICATION_PERMISSION_DENIED)
    }

    private fun record(severity: DiagnosticSeverity, event: DiagnosticEventCode) {
        (application as? ElymBotApplication)?.recordNotificationDiagnostic(severity, event)
    }

    private fun notifyRuntimeStateChanged() {
        (application as? ElymBotApplication)?.onForegroundRuntimeServiceChanged()
    }

    private fun stopStaleStart(startId: Int) {
        releaseWakeLock()
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelfResult(startId)
    }

    companion object {
        internal const val ACTION_START = "com.elymbot.android.action.START_PLATFORM_FOREGROUND"
        internal const val EXTRA_START_REQUEST_ID = "com.elymbot.android.extra.PLATFORM_FOREGROUND_REQUEST_ID"
        private const val NOTIFICATION_CHANNEL_ID = "platform_foreground"
        private const val NOTIFICATION_ID = 103
        private const val NOTIFICATION_REQUEST_CODE = 103
        private const val INVALID_START_REQUEST_ID = -1L
    }
}
