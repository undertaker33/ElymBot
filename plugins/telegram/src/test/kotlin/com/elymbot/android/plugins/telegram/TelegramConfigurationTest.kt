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
    private class TestApi(
        private val unauthorizedGetMeToken: String? = null,
    ) : TelegramApi {
        var calls = 0
        var unauthorizedGetMeCalls = 0
            private set
        override suspend fun call(token: String, method: String, body: JsonObject, file: java.io.File?, field: String?): JsonElement {
            calls++
            if (method == "getMe" && token == unauthorizedGetMeToken) {
                unauthorizedGetMeCalls++
                throw TelegramFailure(401)
            }
            return if (method == "getMe") buildJsonObject {
                put("id", 12345); put("is_bot", true); put("first_name", "Bot"); put("username", "ExampleBot")
            } else buildJsonObject { put("url", "") }
        }
        override suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long = error("unused")
    }

    @Test fun verifiedCandidateIsCommittedOnceAndBoundToIdentity() = runBlocking {
        val api = TestApi()
        val handle = TelegramPlatformHandle(PluginHostContext(ToolInstallationIdentity("telegram", "test"), folder.root), api, TestCipher())
        try {
            val token = "12345:abcdefghijklmnopqrstuvwxyz"
            assertEquals(PlatformVerifiedConfigurationResult.Saved("12345"), handle.verifyConfiguration("token", token))
            assertEquals(2, api.calls)
            assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "99999"))
            assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "12345"))
            handle.verifyConfiguration("token", token)
            assertEquals(PlatformVerifiedConfigurationResult.Saved("12345"), handle.updateVerifiedConfiguration("token", token, "12345"))
            assertEquals(4, api.calls)
        } finally {
            handle.close()
        }
    }

    @Test fun unauthorizedCandidateDoesNotReplacePersistedAccountAndRecoveryStillVerifies() = runBlocking {
        val candidateA = "12345:aaaaaaaaaaaaaaaaaaaa"
        val candidateB = "12346:bbbbbbbbbbbbbbbbbbbb"
        val api = TestApi(candidateB)
        val context = PluginHostContext(ToolInstallationIdentity("telegram", "config-regression"), folder.root)
        val handle = TelegramPlatformHandle(context, api, TestCipher())
        try {
            assertEquals(PluginConfigurationResult.Saved, handle.updateConfiguration("token", candidateA))
            assertEquals(PlatformVerifiedConfigurationResult.Saved("12345"), handle.verifyConfiguration("token", candidateA))

            assertEquals(
                PluginConfigurationResult.Rejected("verification_failed"),
                handle.updateConfiguration("token", candidateB),
            )
            assertEquals(1, api.unauthorizedGetMeCalls)

            assertEquals(
                PlatformVerifiedConfigurationResult.Rejected,
                handle.updateVerifiedConfiguration("token", candidateA, "12345"),
            )
            assertEquals(
                PlatformVerifiedConfigurationResult.Rejected,
                handle.updateVerifiedConfiguration("token", candidateB, "12346"),
            )
        } finally {
            handle.close()
        }

        val persisted = requireNotNull(TelegramAccountStore(folder.root, TestCipher()).read())
        assertTrue(persisted.botId == "12345")
        assertTrue(persisted.token == candidateA)

        val restoredHandle = TelegramPlatformHandle(context, api, TestCipher())
        try {
            assertEquals(PluginConfigurationResult.Saved, restoredHandle.updateConfiguration("token", candidateA))
            val restored = requireNotNull(TelegramAccountStore(folder.root, TestCipher()).read())
            assertTrue(restored.botId == "12345")
            assertTrue(restored.token == candidateA)
        } finally {
            restoredHandle.close()
        }
    }

    @Test fun explicitStopDiscardsCandidate() = runBlocking {
        val api = TestApi()
        val handle = TelegramPlatformHandle(PluginHostContext(ToolInstallationIdentity("telegram", "test"), folder.root), api, TestCipher())
        try {
            val token = "12345:abcdefghijklmnopqrstuvwxyz"
            handle.verifyConfiguration("token", token)
            handle.stop()
            assertEquals(PlatformVerifiedConfigurationResult.Rejected, handle.updateVerifiedConfiguration("token", token, "12345"))
        } finally {
            handle.close()
        }
    }
}
