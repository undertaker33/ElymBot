package com.elymbot.android.runtime.background

import java.util.IdentityHashMap

/** Tracks started Activity instances without owning or duplicating the UI's viewed conversation state. */
internal class PlatformNotificationActivityVisibilityTracker {
    private val startedActivities = IdentityHashMap<Any, Unit>()

    @Synchronized
    fun onActivityStarted(activity: Any): Boolean = startedActivities.put(activity, Unit) == null

    @Synchronized
    fun onActivityStopped(activity: Any): Boolean = startedActivities.remove(activity) != null

    @Synchronized
    fun snapshot(viewedConversationId: String?): PlatformNotificationForegroundVisibility {
        val isAppVisible = startedActivities.isNotEmpty()
        return PlatformNotificationForegroundVisibility(
            isAppVisible = isAppVisible,
            visibleSessionId = viewedConversationId.takeIf { isAppVisible },
        )
    }

    @Synchronized
    fun publishCurrentVisibility(
        viewedConversationId: () -> String?,
        publish: (PlatformNotificationForegroundVisibility) -> Unit,
    ) {
        publish(snapshot(viewedConversationId()))
    }
}
