package com.elymbot.android.heyboxqa

import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/** Synthetic input validation only. No files, application state or network are accessed. */
class HeyboxQaModelInputTest {
    private val token = "qa_" + "A".repeat(43)

    @Before
    fun requireExplicitQaStage() {
        val args = InstrumentationRegistry.getArguments()
        assumeTrue("Synthetic QA input checks are opt-in", args.getString("t04HeyboxQa") == "user-read" &&
            args.getString("t04HeyboxQaUserAction") == "read-once")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        @Suppress("DEPRECATION")
        check(context.packageName == "com.elymbot.android.alpha.debug.qa45b" && BuildConfig.DEBUG &&
            BuildConfig.RELEASE_CHANNEL == "alpha" && info.versionCode == 13 &&
            info.versionName == "0.4.0-alpha.5.local.45b-debug" && args.getString("t04HeyboxQaVersion") == info.versionName
        ) { "Synthetic QA input checks require the isolated alpha debug app" }
    }

    private fun input(url: String, secret: String = token, extra: String = "") =
        """{"baseUrl":"$url","token":"$secret"$extra}""".toByteArray(Charsets.UTF_8)

    @Test
    fun acceptsOnlyTheBoundedLoopbackProxy() {
        val parsed = HeyboxQaModelInput.parse(input("http://127.0.0.1:19445/v1"))
        assertEquals("HeyboxQaModelInput(redacted)", parsed.toString())
        for (url in listOf(
            "http://localhost:19445/v1", "http://[::1]:19445/v1", "http://127.0.0.1:80/v1",
            "http://127.0.0.1:65536/v1", "http://127.0.0.1:19445/v1/", "https://127.0.0.1:19445/v1",
            "http://user@127.0.0.1:19445/v1", "http://127.0.0.1:19445/v1?x=1",
        )) {
            assertTrue(runCatching { HeyboxQaModelInput.parse(input(url)) }.isFailure)
        }
    }

    @Test
    fun rejectsOtherTokensFieldsAndOversizedInput() {
        val url = "http://127.0.0.1:19445/v1"
        for (bytes in listOf(input(url, "sk-" + "A".repeat(43)), input(url, "qa_short"),
            input(url, extra = ",\"other\":true"), ByteArray(1025), byteArrayOf())) {
            val failure = runCatching { HeyboxQaModelInput.parse(bytes) }.exceptionOrNull()
            assertTrue(failure != null && failure.message == "Invalid private QA proxy input")
        }
    }
}
