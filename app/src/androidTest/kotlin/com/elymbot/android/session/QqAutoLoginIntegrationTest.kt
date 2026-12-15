package com.elymbot.android.session

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.runtime.pluginpackage.PluginPackageExpectation
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.ui.PersonaCard
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.AgentRuntime
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqAutoLoginIntegrationTest {
    @Test
    fun signedPluginSettingsSurviveHostRestart(): Unit = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("qqAutoLoginStage")
        assumeTrue(stage != null)
        val expected = when (stage) {
            "disable" -> QqAutoLoginSettingsSnapshot(0, true)
            "enable" -> QqAutoLoginSettingsSnapshot(1, false)
            "verify" -> QqAutoLoginSettingsSnapshot(2, true)
            else -> error("Unknown QQ settings stage")
        }
        val runId = requireNotNull(args.getString("qqAutoLoginRunId"))
        require(UUID.fromString(runId).toString() == runId)
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File(base.cacheDir, "qq-auto-login-$runId")
        val files = File(fixture, "host")
        if (stage == "disable") check(files.mkdir()) else check(files.isDirectory)
        val context = object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = files
            override fun getCacheDir(): File = fixture
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("$name-$runId", mode)
        }
        val expectation = PluginPackageExpectation(
            publisherId = "synthetic.elymbot.tests",
            pluginId = "qq",
            version = "0.0.1-autologin",
            hostApi = "elymbot-plugin-api-v1",
            supportedAbis = android.os.Build.SUPPORTED_ABIS.toSet(),
            trustedPublisherKey = KeyFactory.getInstance("RSA").generatePublic(
                X509EncodedKeySpec(File(fixture, "publisher.der").readBytes()),
            ),
        )
        val manager = PluginRuntimeManager(context)
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        val job = SupervisorJob()
        try {
            manager.restore { expectation }
            if (stage == "disable") {
                manager.install(File(fixture, "qq-0.0.1-autologin.elymbot-plugin"), expectation)
            }
            val installation = manager.statusSnapshot().single { it.pluginId == "qq" }.installationIdentity
            val repository = ElymBotDataRepository(context, database)
            val service = ElymBotSessionService(
                context, repository, RoomModelServiceConnectionProvider(repository), NoModel,
                AgentRuntime { error("Unexpected agent request") }, DefaultSlashCommandParser(),
                scope = CoroutineScope(job + Dispatchers.IO), pluginRuntimeManager = manager,
            )
            service.savePersona(PersonaCard(id = runId, name = "Probe"), makeGlobal = true, createMissingTags = false)
            val mainId = requireNotNull(database.conversationDao().getMain()).id
            suspend fun readPolicy() = withTimeout(15_000L) {
                requireNotNull(service.qqPlatformSettings(mainId).first { it.autoLoginSettings != null }.autoLoginSettings)
            }
            val policy = readPolicy()
            assertEquals(installation, policy.installationIdentity)
            assertEquals(expected, policy.snapshot)
            if (stage != "verify") {
                val enabled = stage == "enable"
                assertEquals(
                    PlatformUiActionResult.Completed,
                    service.updateQqAutoLoginSettings(mainId, policy.installationIdentity, policy.snapshot.revision, enabled),
                )
                assertEquals(QqAutoLoginSettingsSnapshot(expected.revision + 1, enabled), readPolicy().snapshot)
            }
        } finally {
            job.cancelAndJoin()
            database.close()
            if (stage == "verify") {
                var cleaned = false
                try {
                    cleaned = manager.uninstall("qq", deleteData = true)
                } finally {
                    try {
                        deleteFixture(fixture)
                    } finally {
                        base.deleteSharedPreferences("platform_runtime-$runId")
                    }
                }
                assertEquals("Plugin cleanup must complete", true, cleaned)
            }
        }
    }

    private fun deleteFixture(fixture: File) {
        Files.walkFileTree(fixture.toPath(), object : SimpleFileVisitor<Path>() {
            override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                Files.delete(file)
                return FileVisitResult.CONTINUE
            }

            override fun postVisitDirectory(dir: Path, failure: IOException?): FileVisitResult {
                if (failure != null) throw failure
                Files.delete(dir)
                return FileVisitResult.CONTINUE
            }
        })
    }

    private object NoModel : ModelGateway {
        override suspend fun listModels(serviceId: String) = emptyList<String>()
        override suspend fun probe(model: ModelReference): Nothing = error("Unexpected model probe")
        override suspend fun complete(request: ModelRequest): Nothing = error("Unexpected model call")
    }
}
