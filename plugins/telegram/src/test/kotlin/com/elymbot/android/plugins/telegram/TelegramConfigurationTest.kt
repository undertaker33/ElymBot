package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TelegramConfigurationTest {
    @get:Rule val folder = TemporaryFolder()
    private class TestCipher : TelegramSecretCipher {
        override fun encrypt(plain: ByteArray) = plain.copyOf()
        override fun decrypt(encrypted: ByteArray) = encrypted.copyOf()
        override fun deleteKey() {}
    }
    private class TestApi : TelegramApi {
        var calls = 0
        override suspend fun call(token: String, method: String, body: JsonObject, file: java.io.File?, field: String?): JsonElement {
            calls++
            return if (method == "getMe") buildJsonObject {
                put("id", 12345); put("is_bot", true); put("first_name", "Bot"); put("username", "ExampleBot")
            } else buildJsonObject { put("url", "") }
        }
        override suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long = error("unused")
    }

    @Test fun verifiedCandidateIsCommittedOnceAndBoundToIdentity() = runBlocking {
        val api = TestApi()
        val handle = TelegramPlatformHandle(PluginHostContext(ToolInstallationIdentity("telegram", "test"), folder.root), api, TestCipher())
        val token = "12345:abcdefghijklmnopqrstuvwxyz"
        assertEquals(PlatformVerifiedConfigurationResult.Saved("12345"), handle.verifyConfiguration("token", token))
        assertEquals(2, api.calls)
        assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "99999"))
        assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "12345"))
        handle.verifyConfiguration("token", token)
        assertEquals(PlatformVerifiedConfigurationResult.Saved("12345"), handle.updateVerifiedConfiguration("token", token, "12345"))
        assertEquals(4, api.calls)
        handle.close()
    }

    @Test fun explicitStopDiscardsCandidate() = runBlocking {
        val api = TestApi()
        val handle = TelegramPlatformHandle(PluginHostContext(ToolInstallationIdentity("telegram", "test"), folder.root), api, TestCipher())
        val token = "12345:abcdefghijklmnopqrstuvwxyz"
        handle.verifyConfiguration("token", token)
        handle.stop()
        assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "12345"))
        handle.close()
    }
}
