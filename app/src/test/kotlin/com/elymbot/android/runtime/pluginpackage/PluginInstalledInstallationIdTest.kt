package com.elymbot.android.runtime.pluginpackage

import android.content.Context
import android.content.ContextWrapper
import com.elymbot.core.contract.ToolInstallationIdentity
import java.io.File
import java.util.Properties
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PluginInstalledInstallationIdTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun installedIdRequiresRestorationAndRemainsAvailableWhileDisabled() = runBlocking {
        val files = temporaryFolder.newFolder("files")
        writeDisabledInstallation(files)
        val manager = PluginRuntimeManager(filesContext(files))

        assertNull(manager.installedInstallationId(PLUGIN_ID))
        manager.restore { error("Disabled installations must not load a runtime") }

        assertTrue(manager.isRestorationComplete)
        assertEquals(INSTALLATION_ID, manager.installedInstallationId(PLUGIN_ID))
        assertNull(manager.installedInstallationId("missing"))
        assertNull(manager.activeInstallationId(ToolInstallationIdentity(PLUGIN_ID, INSTANCE_ID)))
        assertNull(manager.activeIdentity(PLUGIN_ID, INSTALLATION_ID))
    }

    @Test
    fun uninstallRemovesTheDisabledInstallationId() = runBlocking {
        val files = temporaryFolder.newFolder("files")
        writeDisabledInstallation(files)
        val context = filesContext(files)
        val manager = PluginRuntimeManager(context)
        manager.restore { error("Disabled installations must not load a runtime") }
        assertEquals(INSTALLATION_ID, manager.installedInstallationId(PLUGIN_ID))

        // Android directory cleanup can remain pending in a JVM test.
        manager.uninstall(PLUGIN_ID, deleteData = false)
        assertNull(manager.installedInstallationId(PLUGIN_ID))

        val restored = PluginRuntimeManager(context)
        restored.restore { error("Uninstalled installations must not load a runtime") }
        assertNull(restored.installedInstallationId(PLUGIN_ID))
    }

    private fun writeDisabledInstallation(files: File) {
        val state = File(files, "plugin-packages/state/$PLUGIN_ID.properties")
        check(state.parentFile?.mkdirs() == true)
        val properties = Properties().apply {
            setProperty("formatVersion", "1")
            setProperty("pluginId", PLUGIN_ID)
            setProperty("publisherId", "official-heybox")
            setProperty("version", "1.0.0")
            setProperty("packageId", PACKAGE_ID)
            setProperty("installationId", INSTALLATION_ID)
            setProperty("instanceId", INSTANCE_ID)
            setProperty("enabled", "false")
        }
        state.outputStream().use { properties.store(it, null) }
    }

    private class FilesContext : ContextWrapper(null) {
        lateinit var files: File
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = files
    }

    private fun filesContext(files: File): Context {
        // The Android JVM stub constructor throws. Only the overridden file accessors are used.
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val unsafe = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null)
        val context = unsafeClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, FilesContext::class.java) as FilesContext
        context.files = files
        return context
    }

    private companion object {
        const val PLUGIN_ID = "heybox"
        const val PACKAGE_ID = "00000000-0000-0000-0000-000000000001"
        const val INSTALLATION_ID = "00000000-0000-0000-0000-000000000002"
        const val INSTANCE_ID = "00000000-0000-0000-0000-000000000003"
    }
}
