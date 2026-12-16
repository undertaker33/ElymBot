package com.elymbot.android.session

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class PlatformProcessExit(
    val timestamp: Long,
    val reason: PlatformExitReason,
)

internal enum class PlatformExitReason { USER_REQUESTED, USER_STOPPED, OTHER }

internal suspend fun Mutex.withPlatformStart(
    restoring: Boolean,
    isRunRequested: () -> Boolean,
    start: suspend () -> Boolean,
): Boolean = withLock {
    if (restoring && !isRunRequested()) false else start()
}

private val currentProcessStart: Long by lazy {
    System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())
}

internal fun platformIdsToRestore(preferences: Map<String, *>): List<String> =
    preferences.entries
        .filter { (key, stopped) -> key.startsWith("stopped:") && stopped == false }
        .map { it.key.removePrefix("stopped:") }
        .filter(String::isNotBlank)
        .sorted()

/**
 * A process can be recreated by Android without a new user request. Remember the
 * last process start so an old exit record cannot cancel a subsequent start.
 */
internal fun shouldClearPlatformRunIntent(
    previousStart: Long?,
    exits: List<PlatformProcessExit>?,
    packageUpdatedAt: Long,
    sdk: Int,
): Boolean {
    if (previousStart == null) return false
    // Missing exit evidence cannot establish that a cold restart was system initiated.
    val relevant = exits?.filter { it.timestamp >= previousStart }.orEmpty()
    if (relevant.isEmpty()) return true
    return relevant.any { exit ->
        when (exit.reason) {
            PlatformExitReason.OTHER -> false
            PlatformExitReason.USER_STOPPED -> true
            PlatformExitReason.USER_REQUESTED -> {
                val possibleUpdate = sdk in 30..33 && packageUpdatedAt > previousStart &&
                    exit.timestamp in (packageUpdatedAt - 60_000L)..packageUpdatedAt
                !possibleUpdate
            }
        }
    }
}

internal fun initializePlatformRunIntent(context: Context, preferences: android.content.SharedPreferences) {
    val processStart = currentProcessStart
    val previousStart = preferences.getLong("process-start", 0L).takeIf { it > 0L }
    if (previousStart == processStart) return
    val exits = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && previousStart != null) {
        runCatching {
            val manager = context.getSystemService(ActivityManager::class.java)
            val processName = Application.getProcessName()
            manager.getHistoricalProcessExitReasons(context.packageName, 0, 0)
                .filter { it.processName == processName && it.timestamp < processStart }
                .map {
                    PlatformProcessExit(
                        timestamp = it.timestamp,
                        reason = when (it.reason) {
                            ApplicationExitInfo.REASON_USER_REQUESTED -> PlatformExitReason.USER_REQUESTED
                            ApplicationExitInfo.REASON_USER_STOPPED -> PlatformExitReason.USER_STOPPED
                            else -> PlatformExitReason.OTHER
                        },
                    )
                }
        }.getOrNull()
    } else null
    val updatedAt = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    }.getOrDefault(0L)
    val clear = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        // Older Android releases cannot distinguish force-stop from process death.
        previousStart != null
    } else {
        shouldClearPlatformRunIntent(previousStart, exits, updatedAt, Build.VERSION.SDK_INT)
    }
    val edit = preferences.edit().putLong("process-start", processStart)
    if (clear) {
        preferences.all.keys.filter { it.startsWith("stopped:") }.forEach { edit.putBoolean(it, true) }
    }
    edit.commit()
}
