package com.elymbot.android.plugins.qq

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class QqRuntimeDownloadTest {
    @Test
    fun runtimeUrlsRequireExactHttpsHostPathAndAssetNames() {
        val output = runHelperScript(
            """
            asset=napcat-installer-fb84f1f7.sh
            github_url="${'$'}(github_runtime_asset_url "${'$'}asset")"
            gitee_url="${'$'}(gitee_runtime_asset_url "${'$'}asset")"
            [ "${'$'}github_url" = "${'$'}TEST_GITHUB_BASE/${'$'}asset" ]
            [ "${'$'}gitee_url" = "${'$'}TEST_GITEE_BASE/${'$'}asset" ]
            is_allowed_runtime_download_url "${'$'}github_url" "${'$'}asset" github
            is_allowed_runtime_download_url "${'$'}gitee_url" "${'$'}asset" gitee
            if is_allowed_runtime_download_url "http://github.com/undertaker33/ElymBot/releases/download/v0.2.0-alpha.1/${'$'}asset" "${'$'}asset" github; then exit 11; fi
            if is_allowed_runtime_download_url "https://github.com.evil.example/undertaker33/ElymBot/releases/download/v0.2.0-alpha.1/${'$'}asset" "${'$'}asset" github; then exit 12; fi
            if is_allowed_runtime_download_url "https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.2.0-alpha.1/other.sh" "${'$'}asset" gitee; then exit 13; fi
            if github_runtime_asset_url '../install.sh'; then exit 14; fi
            """.trimIndent(),
        )

        assertEquals(output.text, 0, output.exitCode)
    }

    @Test
    fun interruptedGithubDownloadResumesSamePartOnGiteeWithoutGiteeSpeedGuard() {
        withDownloadHarness(mode = "cross-source") { tempDirectory, output ->
            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))

            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            assertEquals(2, calls.size)
            val github = calls[0].split('|')
            val gitee = calls[1].split('|')
            assertEquals(TEST_GITHUB_URL, github[0])
            assertEquals("30720", github[4])
            assertEquals("10", github[5])
            assertEquals(TEST_GITEE_URL, gitee[0])
            assertEquals("1", gitee[2])
            assertEquals("5", gitee[3])
            assertEquals("", gitee[4])
            assertEquals("", gitee[5])
            assertEquals("130", gitee[6])
            assertEquals(github[1], gitee[1])
        }
    }

    @Test
    fun giteeRange200AfterGithubInterruptionGetsOneCleanGiteeRetry() {
        withDownloadHarness(mode = "cross-range-200") { tempDirectory, output ->
            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))
            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            assertEquals(3, calls.size)
            val github = calls[0].split('|')
            val rejectedRange = calls[1].split('|')
            val cleanRetry = calls[2].split('|')
            assertEquals(TEST_GITHUB_URL, github[0])
            assertEquals("30720", github[4])
            assertEquals("10", github[5])
            assertEquals(TEST_GITEE_URL, rejectedRange[0])
            assertEquals("1", rejectedRange[2])
            assertEquals("5", rejectedRange[3])
            assertEquals("", rejectedRange[4])
            assertEquals("", rejectedRange[5])
            assertEquals("0", cleanRetry[3])
            assertEquals("", cleanRetry[4])
            assertEquals("", cleanRetry[5])
            assertEquals("130", cleanRetry[6])
            assertEquals(TEST_GITEE_URL, cleanRetry[0])
            assertEquals(github[1], rejectedRange[1])
            assertEquals(rejectedRange[1], cleanRetry[1])
        }
    }

    @Test
    fun unsupportedRange200And416EachGetOneCleanRetry() {
        listOf("range-200", "range-416").forEach { mode ->
            withDownloadHarness(mode = mode, seedPartial = true) { tempDirectory, output ->
                assertEquals(output.text, 0, output.exitCode)
                assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))
                val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
                assertEquals(2, calls.size)
                assertEquals("3", calls[0].split('|')[3])
                assertEquals("0", calls[1].split('|')[3])
                assertEquals(TEST_GITHUB_URL, calls[0].substringBefore('|'))
                assertEquals(TEST_GITHUB_URL, calls[1].substringBefore('|'))
            }
        }
    }

    @Test
    fun checksumMismatchRetriesOnceFromGiteeAndPromotesOnlyVerifiedBytes() {
        withDownloadHarness(mode = "checksum-mismatch") { tempDirectory, output ->
            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))
            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            assertEquals(2, calls.size)
            assertEquals(TEST_GITHUB_URL, calls[0].substringBefore('|'))
            assertEquals(TEST_GITEE_URL, calls[1].substringBefore('|'))
            assertEquals("0", calls[1].split('|')[3])
        }
    }

    @Test
    fun completePartIsRevalidatedAndPromotedBeforeAnyNetworkCall() {
        withDownloadHarness(mode = "no-network", seedCompletePart = true) { tempDirectory, output ->
            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))
            assertFalse(Files.exists(tempDirectory.resolve("curl.log")))
        }
    }

    @Test
    fun bundledLauncherBytesMatchTheRuntimePin() {
        val resource = QqRuntimeDownloadTest::class.java
            .getResourceAsStream("/runtime/root_launcher.sh")
            ?: throw AssertionError("QQ runtime launcher resource is missing")
        val bytes = resource.use { it.readBytes() }
        val expectedSize = QqRuntimeAssets::class.java.getDeclaredField("ROOT_LAUNCHER_SIZE_BYTES")
            .apply { isAccessible = true }
            .getLong(null)
        val expectedHash = QqRuntimeAssets::class.java.getDeclaredField("ROOT_LAUNCHER_SHA256")
            .apply { isAccessible = true }
            .get(null) as String
        val actualHash = MessageDigest.getInstance("SHA-256")
            .digest(bytes)
            .joinToString("") { byte -> "%02x".format(byte) }

        assertEquals(expectedSize, bytes.size.toLong())
        assertEquals(expectedHash, actualHash)
    }

    private fun withDownloadHarness(
        mode: String,
        seedPartial: Boolean = false,
        seedCompletePart: Boolean = false,
        verify: (Path, ProcessOutput) -> Unit,
    ) {
        val tempDirectory = Files.createTempDirectory("qq-runtime-download")
        try {
            val binDirectory = Files.createDirectories(tempDirectory.resolve("bin"))
            Files.writeString(binDirectory.resolve("curl"), FAKE_CURL_SCRIPT)
            val prelude = when {
                seedCompletePart -> "printf '%s' \"${'$'}TEST_PAYLOAD\" > \"${'$'}TEST_DESTINATION.part\"\n"
                seedPartial -> "printf abc > \"${'$'}TEST_DESTINATION.part\"\n"
                else -> ""
            }
            val output = runHelperScript(
                """
                export PATH="${'$'}TEST_BIN_DIR:${'$'}PATH"
                chmod +x "${'$'}TEST_BIN_DIR/curl"
                TEST_DESTINATION="${'$'}TEST_TMP_DIR/destination"
                $prelude
                fetch_verified "${'$'}TEST_GITHUB_URL" "${'$'}TEST_DIGEST" "${'$'}TEST_DESTINATION" test-asset application/octet-stream "${'$'}TEST_GITEE_URL"
                [ -f "${'$'}TEST_DESTINATION" ]
                """.trimIndent(),
                tempDirectory,
                mapOf("FAKE_CURL_MODE" to mode),
            )
            verify(tempDirectory, output)
        } finally {
            tempDirectory.toFile().deleteRecursively()
        }
    }

    private fun runHelperScript(
        body: String,
        directory: Path = Files.createTempDirectory("qq-runtime-script"),
        extraEnvironment: Map<String, String> = emptyMap(),
    ): ProcessOutput {
        val temporaryDirectory = directory
        val ownsDirectory = temporaryDirectory.fileName.toString().startsWith("qq-runtime-script")
        try {
            val scriptFile = temporaryDirectory.resolve("helper-test.sh")
            val script = """
                #!/usr/bin/env bash
                set -eu
                $HELPER_SOURCE
                $body
            """.trimIndent() + "\n"
            Files.writeString(scriptFile, script)
            val process = ProcessBuilder(bashExecutable(), shellPath(scriptFile))
                .redirectErrorStream(true)
                .apply {
                    environment().putAll(
                        mapOf(
                            "TEST_TMP_DIR" to shellPath(temporaryDirectory),
                            "TEST_BIN_DIR" to shellPath(temporaryDirectory.resolve("bin")),
                            "TEST_CURL_LOG" to shellPath(temporaryDirectory.resolve("curl.log")),
                            "FAKE_CURL_LOG" to shellPath(temporaryDirectory.resolve("curl.log")),
                            "TEST_PAYLOAD" to PAYLOAD,
                            "TEST_DIGEST" to PAYLOAD_SHA256,
                            "TEST_GITHUB_BASE" to GITHUB_BASE,
                            "TEST_GITEE_BASE" to GITEE_BASE,
                            "TEST_GITHUB_URL" to TEST_GITHUB_URL,
                            "TEST_GITEE_URL" to TEST_GITEE_URL,
                        ),
                    )
                    environment().putAll(extraEnvironment)
                }
                .start()
            val text = process.inputStream.bufferedReader().use { it.readText() }
            return ProcessOutput(process.waitFor(), text)
        } finally {
            if (ownsDirectory) temporaryDirectory.toFile().deleteRecursively()
        }
    }

    private fun bashExecutable(): String {
        if (!System.getProperty("os.name", "").orEmpty().startsWith("Windows", ignoreCase = true)) return "bash"
        val programFiles = System.getenv("ProgramFiles") ?: "C:\\Program Files"
        val gitBash = Path.of(programFiles, "Git", "bin", "bash.exe")
        return if (Files.isRegularFile(gitBash)) gitBash.toString() else "bash"
    }

    private fun shellPath(path: Path): String {
        val absolute = path.toAbsolutePath().toString().replace('\\', '/')
        if (!System.getProperty("os.name", "").orEmpty().startsWith("Windows", ignoreCase = true)) return absolute
        val match = Regex("^([A-Za-z]):/(.*)$").matchEntire(absolute) ?: return absolute
        return "/${match.groupValues[1].lowercase()}/${match.groupValues[2]}"
    }

    private data class ProcessOutput(val exitCode: Int, val text: String)

    private companion object {
        const val GITHUB_BASE = "https://github.com/undertaker33/ElymBot/releases/download/v0.2.0-alpha.1"
        const val GITEE_BASE = "https://gitee.com/untarz/elymbot-plugin-download/releases/download/v0.2.0-alpha.1"
        const val TEST_GITHUB_URL = "$GITHUB_BASE/napcat-installer-fb84f1f7.sh"
        const val TEST_GITEE_URL = "$GITEE_BASE/napcat-installer-fb84f1f7.sh"
        const val PAYLOAD = "abcdefghij"
        val PAYLOAD_SHA256 = MessageDigest.getInstance("SHA-256")
            .digest(PAYLOAD.toByteArray(Charsets.UTF_8))
            .joinToString("") { byte -> "%02x".format(byte) }
        val HELPER_SOURCE: String by lazy {
            val resource = QqRuntimeDownloadTest::class.java
                .getResourceAsStream("/runtime/root_launcher.sh")
                ?: throw AssertionError("QQ runtime launcher resource is missing")
            resource.bufferedReader(Charsets.UTF_8).use { reader ->
                val contents = reader.readText().replace("\r\n", "\n")
                contents.substringAfter("# >>> verified runtime download helpers >>>\n")
                    .substringBefore("# <<< verified runtime download helpers <<<")
                    .trim()
            }
        }

        val FAKE_CURL_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            url=""
            output=""
            resumed=0
            speed_limit=""
            speed_time=""
            max_time=""
            while [ "$#" -gt 0 ]; do
              case "$1" in
                -C) [ "${'$'}{2:-}" = "-" ] && resumed=1; shift 2 ;;
                -o|--output) output="${'$'}2"; shift 2 ;;
                -H) shift 2 ;;
                --speed-limit) speed_limit="${'$'}2"; shift 2 ;;
                --speed-time) speed_time="${'$'}2"; shift 2 ;;
                --max-time) max_time="${'$'}2"; shift 2 ;;
                --connect-timeout|--proto|--proto-redir|--write-out|--retry|--retry-max-time) shift 2 ;;
                -fLsS|-L|-f|-l|-s|-S) shift ;;
                https://*) url="${'$'}1"; shift ;;
                *) shift ;;
              esac
            done
            call_number=0
            if [ -f "${'$'}FAKE_CURL_LOG" ]; then call_number="${'$'}(wc -l < "${'$'}FAKE_CURL_LOG")"; fi
            existing_size=0
            if [ -f "${'$'}output" ]; then existing_size="${'$'}(wc -c < "${'$'}output")"; fi
            printf '%s|%s|%s|%s|%s|%s|%s\n' "${'$'}url" "${'$'}output" "${'$'}resumed" "${'$'}existing_size" "${'$'}speed_limit" "${'$'}speed_time" "${'$'}max_time" >> "${'$'}FAKE_CURL_LOG"
            mkdir -p "${'$'}(dirname "${'$'}output")"
            case "${'$'}FAKE_CURL_MODE" in
              cross-source)
                if [ "${'$'}url" = "${'$'}TEST_GITHUB_URL" ]; then
                  printf '%s' "${'$'}{TEST_PAYLOAD:0:5}" > "${'$'}output"
                  printf '000'
                  exit 28
                fi
                [ "${'$'}url" = "${'$'}TEST_GITEE_URL" ] && [ "${'$'}resumed" = 1 ] && [ "${'$'}existing_size" = 5 ]
                printf '%s' "${'$'}{TEST_PAYLOAD:5}" >> "${'$'}output"
                printf '200'
                ;;
              cross-range-200)
                if [ "${'$'}url" = "${'$'}TEST_GITHUB_URL" ]; then
                  printf '%s' "${'$'}{TEST_PAYLOAD:0:5}" > "${'$'}output"
                  printf '000'
                  exit 28
                fi
                if [ "${'$'}call_number" = 1 ]; then printf '200'; exit 33; fi
                [ "${'$'}url" = "${'$'}TEST_GITEE_URL" ] && [ "${'$'}existing_size" = 0 ]
                printf '%s' "${'$'}TEST_PAYLOAD" > "${'$'}output"
                printf '200'
                ;;
              range-200|range-416)
                if [ "${'$'}call_number" = 0 ]; then
                  if [ "${'$'}FAKE_CURL_MODE" = range-200 ]; then printf '200'; exit 33; fi
                  printf '416'
                  exit 22
                fi
                [ "${'$'}existing_size" = 0 ]
                printf '%s' "${'$'}TEST_PAYLOAD" > "${'$'}output"
                printf '200'
                ;;
              checksum-mismatch)
                if [ "${'$'}call_number" = 0 ]; then
                  printf 'xxxxxxxxxx' > "${'$'}output"
                else
                  printf '%s' "${'$'}TEST_PAYLOAD" > "${'$'}output"
                fi
                printf '200'
                ;;
              *)
                exit 90
                ;;
            esac
            exit 0
        """.trimIndent() + "\n"
    }
}
