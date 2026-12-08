package com.elymbot.android.runtime.background

import android.Manifest
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import java.util.concurrent.atomic.AtomicBoolean

/** Receives committed host facts and emits privacy-safe, per-session merged Android notifications. */
internal class PlatformMessageNotificationHost(
    context: Context,
    private val preferences: PlatformMessageNotificationPreferenceStore =
        SharedPreferencesPlatformMessageNotificationPreferenceStore(context),
) : AutoCloseable {
    private val appContext = context.applicationContext
    private val workerThread = HandlerThread(PLATFORM_MESSAGE_NOTIFICATION_THREAD_NAME).apply { start() }
    private val worker = Handler(workerThread.looper)
    private val closed = AtomicBoolean(false)
    private val pendingEventKeys = LinkedHashSet<String>()
    private val recentlyHandledEventKeys = LinkedHashSet<String>()

    @Volatile
    private var foregroundVisibility = PlatformNotificationForegroundVisibility(
        isAppVisible = null,
        visibleSessionId = null,
    )

    private val notificationManager = NotificationManagerCompat.from(appContext)
    private val debouncer = PlatformMessageNotificationDebouncer(
        scheduler = HandlerPlatformNotificationDelayScheduler(worker),
        dispatch = ::publishBatch,
    )
    private val preferenceListener = preferences.addListener { enabled ->
        if (!enabled) {
            worker.post {
                rememberHandledEvents(pendingEventKeys.toSet())
                pendingEventKeys.clear()
                debouncer.clear()
                cancelMessageNotifications()
            }
        }
    }

    /** Update from the Android host when Activity visibility or the selected visible session changes. */
    fun updateForegroundVisibility(visibility: PlatformNotificationForegroundVisibility) {
        foregroundVisibility = visibility
    }

    /** Accepts source-qualified committed facts only; no body, sender, model output, or credential is carried. */
    fun submit(event: PlatformMessageNotificationEvent): PlatformNotificationSubmissionResult {
        validatePlatformNotificationEvent(event)?.let { return it }
        if (closed.get()) return PlatformNotificationSubmissionResult.HOST_CLOSED
        val eventKey = platformNotificationEventKey(event)
        val posted = worker.post {
            if (closed.get()) return@post
            if (eventKey in pendingEventKeys || eventKey in recentlyHandledEventKeys) return@post
            if (runCatching { preferences.hasHandledEvent(eventKey) }.getOrDefault(true)) {
                rememberHandledEvents(setOf(eventKey))
                return@post
            }
            if (pendingEventKeys.size >= MAX_PENDING_NOTIFICATION_EVENT_IDS) return@post
            if (debouncer.offer(event.sessionId, eventKey)) pendingEventKeys += eventKey
        }
        return if (posted) PlatformNotificationSubmissionResult.QUEUED else PlatformNotificationSubmissionResult.HOST_CLOSED
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        preferenceListener.close()
        worker.post {
            debouncer.clear()
            pendingEventKeys.clear()
            workerThread.quitSafely()
        }
    }

    private fun publishBatch(batch: PlatformMessageNotificationBatch) {
        pendingEventKeys.removeAll(batch.eventKeys)
        if (closed.get() || ensurePlatformMessageNotificationChannel(appContext) != true) return
        val eligibility = readNotificationEligibility()
        val suppression = notificationSuppressionReason(batch.sessionId, eligibility)
        if (suppression != null) {
            when (suppression) {
                PlatformNotificationSuppressionReason.APP_SWITCH_DISABLED,
                PlatformNotificationSuppressionReason.PERMISSION_DENIED,
                PlatformNotificationSuppressionReason.APP_NOTIFICATIONS_DISABLED,
                PlatformNotificationSuppressionReason.CHANNEL_UNAVAILABLE,
                PlatformNotificationSuppressionReason.CHANNEL_DISABLED -> cancelMessageNotifications()
                PlatformNotificationSuppressionReason.TARGET_SESSION_VISIBLE ->
                    notificationManager.cancel(notificationTag(batch.sessionId), SESSION_NOTIFICATION_ID)
                else -> Unit
            }
            if (suppression != PlatformNotificationSuppressionReason.PLATFORM_STATE_UNKNOWN &&
                suppression != PlatformNotificationSuppressionReason.CHANNEL_UNAVAILABLE
            ) {
                rememberHandledEvents(batch.eventKeys)
            }
            return
        }
        val navigation = platformMessageNotificationNavigationSpec(batch.sessionId) ?: return
        val notification = buildNotification(batch, navigation)
        val posted = runCatching {
            notificationManager.notify(notificationTag(batch.sessionId), SESSION_NOTIFICATION_ID, notification)
            true
        }.getOrDefault(false)
        if (posted) rememberHandledEvents(batch.eventKeys)
    }

    private fun rememberHandledEvents(eventKeys: Set<String>) {
        if (eventKeys.isEmpty()) return
        recentlyHandledEventKeys.addAll(eventKeys)
        while (recentlyHandledEventKeys.size > MAX_RECENT_NOTIFICATION_EVENT_IDS) {
            recentlyHandledEventKeys.remove(recentlyHandledEventKeys.first())
        }
        runCatching { preferences.recordHandledEvents(eventKeys) }
    }

    private fun readNotificationEligibility(): PlatformNotificationEligibility {
        val notificationPermissionGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrNull()
        } else {
            true
        }
        val appNotificationsEnabled = runCatching { notificationManager.areNotificationsEnabled() }.getOrNull()
        val channelState = runCatching {
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return@runCatching null
            val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
                ?: return@runCatching false to null
            true to (channel.importance != NotificationManager.IMPORTANCE_NONE)
        }.getOrNull()
        val deviceUnlocked = runCatching {
            appContext.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked?.not()
        }.getOrNull()
        return PlatformNotificationEligibility(
            appSwitchEnabled = runCatching { preferences.areEnabled() }.getOrNull(),
            notificationPermissionGranted = notificationPermissionGranted,
            appNotificationsEnabled = appNotificationsEnabled,
            messageChannelExists = channelState?.first,
            messageChannelEnabled = channelState?.second,
            deviceUnlocked = deviceUnlocked,
            foregroundVisibility = foregroundVisibility,
        )
    }

    private fun buildNotification(
        batch: PlatformMessageNotificationBatch,
        navigation: PlatformMessageNotificationNavigationSpec,
    ): Notification {
        val contentIntent = PendingIntent.getActivity(
            appContext,
            SESSION_NOTIFICATION_REQUEST_CODE,
            Intent(appContext, MainActivity::class.java).apply {
                action = navigation.action
                data = Uri.parse(navigation.dataUri)
                flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_PLATFORM_NOTIFICATION_SESSION_ID, navigation.sessionId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(appContext, PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.mipmap.icon)
            .setContentTitle(appContext.getString(R.string.platform_message_notification_title))
            .setContentText(
                appContext.resources.getQuantityString(
                    R.plurals.platform_message_notification_count,
                    batch.eventCount,
                    batch.eventCount,
                ),
            )
            .setNumber(batch.eventCount)
            .setContentIntent(contentIntent)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
            .build()
    }

    private fun notificationTag(sessionId: String): String = "$PLATFORM_MESSAGE_NOTIFICATION_TAG_PREFIX$sessionId"

    private fun cancelMessageNotifications() {
        runCatching {
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return@runCatching
            manager.activeNotifications
                .filter { it.id == SESSION_NOTIFICATION_ID && it.tag?.startsWith(PLATFORM_MESSAGE_NOTIFICATION_TAG_PREFIX) == true }
                .forEach { notification ->
                    notificationManager.cancel(notification.tag, notification.id)
                }
        }
    }

    private class HandlerPlatformNotificationDelayScheduler(
        private val handler: Handler,
    ) : PlatformNotificationDelayScheduler {
        override fun nowMillis(): Long = SystemClock.uptimeMillis()

        override fun schedule(delayMillis: Long, task: () -> Unit): PlatformNotificationCancellable {
            val runnable = Runnable(task)
            handler.postDelayed(runnable, delayMillis)
            return PlatformNotificationCancellable { handler.removeCallbacks(runnable) }
        }
    }

    private companion object {
        const val PLATFORM_MESSAGE_NOTIFICATION_THREAD_NAME = "platform-message-notifications"
        const val PLATFORM_MESSAGE_NOTIFICATION_TAG_PREFIX = "session:"
        const val SESSION_NOTIFICATION_ID = 201
        const val SESSION_NOTIFICATION_REQUEST_CODE = 201
        const val MAX_PENDING_NOTIFICATION_EVENT_IDS = 2_048
        const val MAX_RECENT_NOTIFICATION_EVENT_IDS = 512
    }
}

/** Creates the user-configurable channel once; later calls preserve Android user's channel choices. */
internal fun ensurePlatformMessageNotificationChannel(context: Context): Boolean? {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
    return runCatching {
        val manager = context.applicationContext.getSystemService(NotificationManager::class.java) ?: return@runCatching null
        if (manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) == null) {
            val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val attributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            manager.createNotificationChannel(
                NotificationChannel(
                    PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID,
                    context.getString(R.string.platform_message_notification_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT,
                ).apply {
                    description = context.getString(R.string.platform_message_notification_channel_description)
                    setSound(sound, attributes)
                    enableVibration(true)
                    setShowBadge(true)
                    lockscreenVisibility = Notification.VISIBILITY_PRIVATE
                },
            )
        }
        manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
    }.getOrNull()
}

internal const val EXTRA_PLATFORM_NOTIFICATION_SESSION_ID =
    "com.elymbot.android.extra.NOTIFICATION_SESSION_ID"
