package com.elymbot.android

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.Configuration
import android.content.res.Resources
import android.graphics.Color
import android.os.Bundle
import android.view.animation.PathInterpolator
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.AppearancePreferences
import com.elymbot.android.data.MotionMode
import com.elymbot.android.runtime.background.PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION
import com.elymbot.android.runtime.background.EXTRA_PLATFORM_NOTIFICATION_SESSION_ID
import com.elymbot.android.runtime.background.PlatformNotificationDestination
import com.elymbot.android.runtime.background.PlatformNotificationRouteState
import com.elymbot.android.runtime.background.PlatformNotificationSessionRoute
import com.elymbot.android.runtime.background.decodePlatformMessageNotificationDestination
import com.elymbot.android.runtime.background.platformMessageNotificationNavigationSpec
import com.elymbot.android.ui.ElymBotApp

class MainActivity : AppCompatActivity() {
    internal val platformNotificationRouteState = PlatformNotificationRouteState()

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        super.onCreate(savedInstanceState)
        platformNotificationRouteState.restoreConsumed(
            savedInstanceState?.getStringArrayList(KEY_CONSUMED_NOTIFICATION_ROUTE_IDS).orEmpty(),
        )
        restorePlatformNotificationRoute(savedInstanceState)
        acceptPlatformNotificationIntent(intent)
        val preferences = AppearancePreferences(this)
        var motionMode by mutableStateOf(preferences.readMotionMode())
        splashScreen.setOnExitAnimationListener { splash ->
            if (motionMode == MotionMode.REDUCED || !ValueAnimator.areAnimatorsEnabled()) {
                splash.remove()
            } else {
                val icon = splash.iconView
                val overlay = splash.view
                ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = SplashExitDurationMillis
                    interpolator = PathInterpolator(0.20f, 0.54f, 0.30f, 1f)
                    addUpdateListener {
                        val progress = it.animatedFraction
                        val iconScale = 1f + 0.08f * progress
                        icon.scaleX = iconScale
                        icon.scaleY = iconScale
                        overlay.alpha = 1f - progress
                    }
                    addListener(object : AnimatorListenerAdapter() {
                        override fun onAnimationEnd(animation: Animator) {
                            splash.remove()
                        }
                    })
                    start()
                }
            }
        }
        var appearanceMode by mutableStateOf(preferences.read())
        val detectDarkMode: (Resources) -> Boolean = { resources ->
            val nightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
            appearanceMode.useDarkTheme(nightMode == Configuration.UI_MODE_NIGHT_YES)
        }
        val statusStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT, detectDarkMode)
        val navigationStyle = SystemBarStyle.auto(DefaultLightNavigationScrim, DefaultDarkNavigationScrim, detectDarkMode)
        enableEdgeToEdge(statusStyle, navigationStyle)
        setContent {
            ElymBotApp(
                service = (application as ElymBotApplication).uiService,
                appearanceMode = appearanceMode,
                darkTheme = appearanceMode.useDarkTheme(isSystemInDarkTheme()),
                motionMode = motionMode,
                onMotionModeChange = { mode ->
                    if (motionMode != mode) {
                        preferences.writeMotionMode(mode)
                        motionMode = mode
                    }
                },
                onAppearanceModeChange = { mode ->
                    if (appearanceMode != mode) {
                        preferences.write(mode)
                        appearanceMode = mode
                        enableEdgeToEdge(statusStyle, navigationStyle)
                    }
                },
                pendingNotificationRoute = platformNotificationRouteState.pending,
                onConsumeNotificationRoute = ::consumePlatformNotificationRoute,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        acceptPlatformNotificationIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        platformNotificationRouteState.pending.value?.let { request ->
            outState.putString(KEY_NOTIFICATION_ROUTE_REQUEST_ID, request.requestId)
            outState.putString(KEY_NOTIFICATION_ROUTE_SESSION_ID, request.destination.sessionId)
        }
        platformNotificationRouteState.consumedRequestIds().takeIf { it.isNotEmpty() }?.let { requestIds ->
            outState.putStringArrayList(KEY_CONSUMED_NOTIFICATION_ROUTE_IDS, ArrayList(requestIds))
        }
    }

    internal fun consumePlatformNotificationRoute(
        requestId: String,
        resolvedOwnerId: String?,
    ): PlatformNotificationSessionRoute? {
        val request = platformNotificationRouteState.pending.value
            ?.takeIf { it.requestId == requestId }
            ?: return null
        val route = platformNotificationRouteState.consume(requestId, resolvedOwnerId)
        if (platformNotificationRouteState.pending.value == null &&
            platformNotificationDestination(intent) == request.destination
        ) {
            setIntent(intent.withoutPlatformNotificationRoute())
        }
        return route
    }

    private fun acceptPlatformNotificationIntent(intent: Intent) {
        if (intent.action != PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION) return
        platformNotificationRouteState.accept(intent)
    }

    private fun platformNotificationDestination(intent: Intent): PlatformNotificationDestination? =
        decodePlatformMessageNotificationDestination(
            action = intent.action,
            sessionIdExtra = intent.getStringExtra(EXTRA_PLATFORM_NOTIFICATION_SESSION_ID),
            dataUri = intent.dataString,
        )

    private fun restorePlatformNotificationRoute(savedInstanceState: Bundle?) {
        val requestId = savedInstanceState?.getString(KEY_NOTIFICATION_ROUTE_REQUEST_ID) ?: return
        val sessionId = savedInstanceState.getString(KEY_NOTIFICATION_ROUTE_SESSION_ID) ?: return
        val navigation = platformMessageNotificationNavigationSpec(sessionId) ?: return
        val destination = decodePlatformMessageNotificationDestination(
            navigation.action,
            navigation.sessionId,
            navigation.dataUri,
        ) ?: return
        platformNotificationRouteState.restore(requestId, destination)
    }

    private fun Intent.withoutPlatformNotificationRoute(): Intent = Intent(this).apply {
        action = null
        data = null
        removeExtra(com.elymbot.android.runtime.background.EXTRA_PLATFORM_NOTIFICATION_SESSION_ID)
    }
}

private const val KEY_NOTIFICATION_ROUTE_REQUEST_ID = "platform_notification_route_request_id"
private const val KEY_NOTIFICATION_ROUTE_SESSION_ID = "platform_notification_route_session_id"
private const val KEY_CONSUMED_NOTIFICATION_ROUTE_IDS = "platform_consumed_notification_route_ids"

private const val SplashExitDurationMillis = 440L

private fun AppearanceMode.useDarkTheme(systemDark: Boolean): Boolean = when (this) {
    AppearanceMode.SYSTEM -> systemDark
    AppearanceMode.LIGHT -> false
    AppearanceMode.DARK -> true
}

// AndroidX's default compatibility scrims for pre-Android 10 navigation bars.
private val DefaultLightNavigationScrim = Color.argb(230, 255, 255, 255)
private val DefaultDarkNavigationScrim = Color.argb(128, 27, 27, 27)
