package com.elymbot.android.plugins.qq

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqNapCatLoginApiTest {
    @Test fun onlyConfirmedKickAfterReconnectingEnablesQrRecovery() = runBlocking {
        val directory = Files.createTempDirectory("qq-offline-phase").toFile()
        try {
            var phase = "reconnecting"
            var error = "[KickedOffLine] synthetic"
            val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
                writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
            }) { url ->
                val body = if (url.path == "/api/auth/login") {
                    """{"code":0,"data":{"Credential":"synthetic"}}"""
                } else {
                    """{"code":0,"data":{"isLogin":false,"isOffline":false,"loginPhase":"$phase","loginError":"$error"}}"""
                }
                QqNapCatFixedResponseConnection(url, body)
            }
            assertFalse(api.status().kickedOffline)
            phase = "offline"
            assertTrue(api.status().kickedOffline)
            error = "[SelfOffline] synthetic"
            assertFalse(api.status().kickedOffline)
            error = ""
            assertFalse(api.status().kickedOffline)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun retryAfterAcceptsSecondsAndHttpDate() {
        assertEquals(120L, retryAfterSeconds("120", 0))
        assertEquals(120L, retryAfterSeconds("Thu, 01 Jan 1970 00:02:00 GMT", 0))
        assertNull(retryAfterSeconds("invalid", 0))
    }

    @Test
    fun failedOrRestrictedQuickSubmissionIsNeverReportedAsSuccessful() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("qq-quick-failure").toFile()
        try {
            val secret = File(directory, "secrets.env").apply {
                writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
            }
            var restricted = false
            var lostResponse = false
            var submissions = 0
            val api = QqNapCatLoginApi(secret) { url ->
                when (url.path) {
                    "/api/auth/login" -> QqNapCatFixedResponseConnection(
                        url, """{"code":0,"data":{"Credential":"synthetic"}}""",
                    )
                    "/api/QQLogin/GetQuickLoginList" -> QqNapCatFixedResponseConnection(url, """{"code":0,"data":["1000"]}""")
                    "/api/QQLogin/SetQuickLogin" -> {
                        submissions++
                        if (lostResponse) object : QqNapCatFixedResponseConnection(url, "") {
                            override fun getResponseCode(): Int = throw java.io.IOException("synthetic timeout")
                        } else if (restricted) object : QqNapCatFixedResponseConnection(url, "") {
                            override fun getResponseCode() = 429
                        } else QqNapCatFixedResponseConnection(url, """{"code":-1,"data":null}""")
                    }
                    else -> error("Unexpected endpoint")
                }
            }
            assertEquals(QqQuickLoginResult.SUBMISSION_REJECTED, api.quickLogin("1000"))
            restricted = true
            assertTrue(runCatching { api.quickLogin("1000") }.exceptionOrNull() is QqNapCatAccessRestricted)
            lostResponse = true
            assertEquals(QqQuickLoginResult.REJECTED_OR_UNKNOWN, api.quickLogin("1000"))
            assertEquals(3, submissions)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun quickLoginRequiresTheExactEligibleAccountAndUsesAuthenticatedPost() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("qq-quick-login").toFile()
        val requests = mutableListOf<QqNapCatFixedResponseConnection>()
        var list = """["2000", "1000"]"""
        val api = QqNapCatLoginApi(File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }) { url ->
            val body = when (url.path) {
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/GetQuickLoginList" -> """{"code":0,"data":$list}"""
                "/api/QQLogin/SetQuickLogin" -> """{"code":0,"data":null}"""
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, body).also { requests += it }
        }
        try {
            assertEquals(QqQuickLoginResult.FINISHED, api.quickLogin("invalid"))
            assertTrue(requests.isEmpty())
            assertEquals(QqQuickLoginResult.SUBMITTED, api.quickLogin("1000"))
            val request = requests.last()
            assertEquals("/api/QQLogin/SetQuickLogin", request.url.path)
            assertEquals("POST", request.requestMethod)
            assertEquals("""{"uin":"1000"}""", request.bodyText())
            assertTrue(request.getRequestProperty("Authorization").startsWith("Bearer "))
            requests.clear()
            list = """["2000"]"""
            assertEquals(QqQuickLoginResult.FINISHED, api.quickLogin("1000"))
            assertFalse(requests.any { it.url.path.endsWith("/SetQuickLogin") })
            list = """{"unexpected":"1000"}"""
            assertEquals(QqQuickLoginResult.LIST_PENDING, api.quickLogin("1000"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun readsIdentityOnlyAfterLoginIsReadyWhenStatusOmitsUin() = runBlocking {
        val directory = kotlin.io.path.createTempDirectory("qq-login-status").toFile()
        val secretFile = File(directory, "secrets.env").apply {
            writeText("NAPCAT_WEBUI_SECRET_KEY=synthetic-secret\n")
        }
        val api = QqNapCatLoginApi(secretFile) { url ->
            val body = when (url.path) {
                "/api/auth/login" -> """{"code":0,"data":{"Credential":"synthetic-credential"}}"""
                "/api/QQLogin/CheckLoginStatus" -> """{"code":0,"data":{"isLogin":true,"coreReady":true}}"""
                "/api/QQLogin/GetQQLoginInfo" -> """{"code":0,"data":{"uin":"1000","online":true}}"""
                else -> error("Unexpected endpoint")
            }
            QqNapCatFixedResponseConnection(url, body)
        }

        try {
            val status = api.status()
            assertTrue(status.isLoggedIn)
            assertTrue(status.coreReady)
            assertEquals("1000", status.accountId)
            assertFalse(status.qrContent != null)
        } finally {
            directory.deleteRecursively()
        }
    }

}

internal open class QqNapCatFixedResponseConnection(
    url: URL,
    private val responseBody: String,
) : HttpURLConnection(url) {
    private val requestBody = ByteArrayOutputStream()

    fun bodyText(): String = requestBody.toString(Charsets.UTF_8.name())

    override fun disconnect() = Unit

    override fun usingProxy(): Boolean = false

    override fun connect() = Unit

    override fun getResponseCode(): Int = HTTP_OK

    override fun getInputStream(): InputStream = ByteArrayInputStream(responseBody.toByteArray(Charsets.UTF_8))

    override fun getOutputStream(): OutputStream = requestBody
}
