package com.elymbot.android.runtime.pluginpackage

import com.elymbot.core.contract.PluginConfigurationField
import org.junit.Assert.assertEquals
import org.junit.Test

class PluginConfigurationReadinessTest {
    @Test
    fun onlyUnambiguousConfiguredFieldNamesAreRetained() {
        val configured = PluginConfigurationField("search_key", secret = true, configured = true)
        val missing = PluginConfigurationField("extract_key", secret = true, configured = false)
        assertEquals(setOf("search_key"), configuredFieldNames(listOf(configured, missing)))
        assertEquals(emptySet<String>(), configuredFieldNames(listOf(configured, configured)))
        assertEquals(emptySet<String>(), configuredFieldNames(listOf(configured.copy(configured = false))))
    }
}
