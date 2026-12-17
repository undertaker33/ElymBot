package com.elymbot.android.session

import android.app.ActivityManager
import android.content.Context

/** Device readings used for an estimate. Available memory is a point-in-time value. */
data class PlatformDeviceCapacity(
    val cpuCores: Int,
    val availableMemoryBytes: Long,
    val totalMemoryBytes: Long,
    val lowMemory: Boolean,
)

enum class PlatformDeviceTier { LOW, MIDDLE, HIGH }

/** Independent user-adjustable budgets. Online weight is not a count of sessions or requests. */
data class PlatformConcurrencyLimits(
    val onlineWeight: Int,
    val sessions: Int,
    val modelRequests: Int,
) {
    init {
        require(onlineWeight > 0 && sessions > 0 && modelRequests > 0)
    }
}

data class PlatformDeviceRecommendation(
    val tier: PlatformDeviceTier,
    val limits: PlatformConcurrencyLimits,
)

private const val GIB = 1024L * 1024 * 1024
private const val NAPCAT_PLUGIN_ID = "qq"

/** Conservative estimates, not measured device performance or a platform start restriction. */
internal fun recommendPlatformConcurrency(capacity: PlatformDeviceCapacity): PlatformDeviceRecommendation {
    val tier = when {
        capacity.lowMemory -> PlatformDeviceTier.LOW
        capacity.cpuCores >= 8 && capacity.totalMemoryBytes >= 8 * GIB &&
            capacity.availableMemoryBytes >= 4 * GIB -> PlatformDeviceTier.HIGH
        capacity.cpuCores >= 4 && capacity.totalMemoryBytes >= 4 * GIB &&
            capacity.availableMemoryBytes >= 2 * GIB -> PlatformDeviceTier.MIDDLE
        else -> PlatformDeviceTier.LOW
    }
    val limits = when (tier) {
        PlatformDeviceTier.HIGH -> PlatformConcurrencyLimits(onlineWeight = 8, sessions = 4, modelRequests = 3)
        PlatformDeviceTier.MIDDLE -> PlatformConcurrencyLimits(onlineWeight = 3, sessions = 3, modelRequests = 2)
        PlatformDeviceTier.LOW -> PlatformConcurrencyLimits(onlineWeight = 1, sessions = 1, modelRequests = 1)
    }
    return PlatformDeviceRecommendation(tier, limits)
}

/** NapCat runs its own Linux environment and is estimated at three ordinary platforms. */
internal fun platformOnlineWeight(pluginId: String): Int = if (pluginId == NAPCAT_PLUGIN_ID) 3 else 1

internal fun platformSelectionWeight(pluginIds: Set<String>): Long =
    pluginIds.sumOf { platformOnlineWeight(it).toLong() }

internal fun decodePlatformConcurrencyLimits(encoded: String?): PlatformConcurrencyLimits? {
    val values = encoded?.split(',') ?: return null
    if (values.size != 3) return null
    val numbers = values.map { it.toIntOrNull()?.takeIf { value -> value > 0 } ?: return null }
    return PlatformConcurrencyLimits(numbers[0], numbers[1], numbers[2])
}

/** Suggest a deterministic set without changing the user's selection. A single platform can run alone. */
internal fun suggestPlatformSelection(availablePluginIds: Set<String>, limits: PlatformConcurrencyLimits): Set<String> {
    val result = linkedSetOf<String>()
    var weight = 0L
    for (id in availablePluginIds.sortedWith(compareBy<String> { platformOnlineWeight(it) }.thenBy { it })) {
        val nextWeight = weight + platformOnlineWeight(id)
        if (nextWeight <= limits.onlineWeight) {
            result += id
            weight = nextWeight
        }
    }
    if (result.isEmpty()) availablePluginIds.sorted().firstOrNull()?.let(result::add)
    return result
}

internal fun platformDeviceCapacity(context: Context): PlatformDeviceCapacity {
    val memory = ActivityManager.MemoryInfo()
    val read = runCatching {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@runCatching false
        manager.getMemoryInfo(memory)
        true
    }.getOrDefault(false)
    return PlatformDeviceCapacity(
        cpuCores = Runtime.getRuntime().availableProcessors(),
        availableMemoryBytes = if (read) memory.availMem else 0L,
        totalMemoryBytes = if (read) memory.totalMem else 0L,
        lowMemory = !read || memory.lowMemory,
    )
}

/** Null clears the override and returns to the current device estimate. */
internal class PlatformConcurrencyPreferences(context: Context) {
    private val preferences = context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    fun read(): PlatformConcurrencyLimits? = decodePlatformConcurrencyLimits(preferences.getString(KEY_LIMITS, null))

    fun write(limits: PlatformConcurrencyLimits?) {
        val edit = preferences.edit()
        if (limits == null) edit.remove(KEY_LIMITS)
        else edit.putString(KEY_LIMITS, "${limits.onlineWeight},${limits.sessions},${limits.modelRequests}")
        edit.apply()
    }

    fun effective(capacity: PlatformDeviceCapacity): PlatformConcurrencyLimits =
        read() ?: recommendPlatformConcurrency(capacity).limits

    private companion object {
        const val PREFERENCES = "platform_concurrency"
        const val KEY_LIMITS = "limits"
    }
}
