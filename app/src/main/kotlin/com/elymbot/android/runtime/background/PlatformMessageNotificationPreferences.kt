package com.elymbot.android.runtime.background

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray

internal const val DEFAULT_PLATFORM_MESSAGE_NOTIFICATIONS_ENABLED = true

internal interface PlatformMessageNotificationPreferenceStore {
    fun areEnabled(): Boolean

    suspend fun setEnabled(enabled: Boolean): Boolean

    /** Re-enables a legacy app-level switch only after the user chooses the notification permission action. */
    fun enableForUserAction(): Boolean = true

    fun hasHandledEvent(eventKey: String): Boolean

    fun recordHandledEvents(eventKeys: Set<String>): Boolean

    fun addListener(listener: (Boolean) -> Unit): AutoCloseable
}

/** Persists the app switch and bounded event identities without retaining message content. */
internal class SharedPreferencesPlatformMessageNotificationPreferenceStore(
    context: Context,
) : PlatformMessageNotificationPreferenceStore {
    private val preferences = context.applicationContext.getSharedPreferences(
        PREFERENCES_NAME,
        Context.MODE_PRIVATE,
    )

    override fun areEnabled(): Boolean =
        preferences.getBoolean(NOTIFICATIONS_ENABLED_KEY, DEFAULT_PLATFORM_MESSAGE_NOTIFICATIONS_ENABLED)

    override suspend fun setEnabled(enabled: Boolean): Boolean = withContext(Dispatchers.IO) {
        preferences.edit().putBoolean(NOTIFICATIONS_ENABLED_KEY, enabled).commit()
    }

    override fun enableForUserAction(): Boolean {
        preferences.edit().putBoolean(NOTIFICATIONS_ENABLED_KEY, true).apply()
        return true
    }

    override fun hasHandledEvent(eventKey: String): Boolean = synchronized(eventStoreLock) {
        eventKey in readRecentEventIds()
    }

    override fun recordHandledEvents(eventKeys: Set<String>): Boolean = synchronized(eventStoreLock) {
        if (eventKeys.isEmpty()) return@synchronized true
        val recentIds = readRecentEventIds()
        val updated = recentIds.toMutableList()
        eventKeys.forEach { eventKey ->
            updated.remove(eventKey)
            updated.add(eventKey)
        }
        while (updated.size > MAX_RECENT_NOTIFICATION_EVENT_IDS) updated.removeAt(0)
        preferences.edit()
            .putString(RECENT_EVENT_IDS_KEY, JSONArray(updated).toString())
            .commit()
    }

    override fun addListener(listener: (Boolean) -> Unit): AutoCloseable {
        val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { shared, key ->
            if (key == NOTIFICATIONS_ENABLED_KEY) {
                listener(shared.getBoolean(NOTIFICATIONS_ENABLED_KEY, DEFAULT_PLATFORM_MESSAGE_NOTIFICATIONS_ENABLED))
            }
        }
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
        return AutoCloseable { preferences.unregisterOnSharedPreferenceChangeListener(preferenceListener) }
    }

    private fun readRecentEventIds(): MutableList<String> {
        val stored = preferences.getString(RECENT_EVENT_IDS_KEY, null) ?: return mutableListOf()
        val array = runCatching { JSONArray(stored) }.getOrNull() ?: return mutableListOf()
        return buildList {
            val firstIndex = (array.length() - MAX_RECENT_NOTIFICATION_EVENT_IDS).coerceAtLeast(0)
            for (index in firstIndex until array.length()) {
                array.optString(index).takeIf(String::isNotBlank)?.let(::add)
            }
        }.toMutableList()
    }

    private companion object {
        const val PREFERENCES_NAME = "platform_message_notification_preferences"
        const val NOTIFICATIONS_ENABLED_KEY = "message_notifications_enabled"
        const val RECENT_EVENT_IDS_KEY = "recent_event_ids"
        const val MAX_RECENT_NOTIFICATION_EVENT_IDS = 512
        val eventStoreLock = Any()
    }
}
