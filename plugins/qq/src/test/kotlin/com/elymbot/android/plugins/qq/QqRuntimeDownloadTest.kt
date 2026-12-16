package com.elymbot.android.plugins.qq

import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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
    fun finalSourceDownloadRetriesWithBackoffAndKeepsPartialData() {
        withDownloadHarness(mode = "final-source-retry", maxTime = 600) { tempDirectory, output ->
            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("destination")))

            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            assertEquals(3, calls.size)
            val finalSourceFirstAttempt = calls[1].split('|')
            val finalSourceRetry = calls[2].split('|')
            assertEquals(TEST_GITEE_URL, finalSourceFirstAttempt[0])
            assertEquals("1", finalSourceRetry[2])
            assertEquals("3", finalSourceRetry[3])
            assertEquals("600", finalSourceFirstAttempt[6])
            assertEquals("600", finalSourceRetry[6])
            assertEquals(listOf("1"), Files.readAllLines(tempDirectory.resolve("sleep.log")))
        }
    }

    @Test
    fun finalSourceRetriesAreBoundedToThreeAttempts() {
        withDownloadHarness(mode = "final-source-fail") { tempDirectory, output ->
            assertTrue(output.text, output.exitCode != 0)
            assertFalse(Files.exists(tempDirectory.resolve("destination")))

            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            assertEquals(4, calls.size)
            assertEquals(3, calls.count { it.startsWith(TEST_GITEE_URL) })
            assertEquals(listOf("1", "2"), Files.readAllLines(tempDirectory.resolve("sleep.log")))
        }
    }

    @Test
    fun tencentSignedUrlIsPinnedRenewedAndPromotedOnlyAfterHashAndIdentityChecks() {
        val tempDirectory = Files.createTempDirectory("qq-tencent-download")
        try {
            val binDirectory = Files.createDirectories(tempDirectory.resolve("bin"))
            Files.writeString(binDirectory.resolve("curl"), FAKE_TENCENT_CURL_SCRIPT)
            Files.writeString(binDirectory.resolve("jq"), FAKE_JQ_SCRIPT)
            Files.writeString(binDirectory.resolve("dpkg-deb"), FAKE_DPKG_DEB_SCRIPT)
            Files.writeString(binDirectory.resolve("sleep"), FAKE_SLEEP_SCRIPT)

            val output = runHelperScript(
                """
                export PATH="${'$'}TEST_BIN_DIR:${'$'}PATH"
                chmod +x "${'$'}TEST_BIN_DIR/curl" "${'$'}TEST_BIN_DIR/jq" "${'$'}TEST_BIN_DIR/dpkg-deb" "${'$'}TEST_BIN_DIR/sleep"
                QQ_SIGN_ENDPOINT="${'$'}TEST_SIGN_ENDPOINT"
                TEST_DESTINATION="${'$'}TEST_TMP_DIR/QQ.deb"
                TEST_SIZE="${'$'}{#TEST_PAYLOAD}"
                fetch_tencent_qq_deb "${'$'}TEST_DESTINATION" "${'$'}TEST_STATIC_URL" "${'$'}TEST_DIGEST" "${'$'}TEST_SIZE" "${'$'}TEST_QQ_PACKAGE" "${'$'}TEST_QQ_VERSION" "${'$'}TEST_QQ_ARCH" 1800
                [ -f "${'$'}TEST_DESTINATION" ]
                [ ! -e "${'$'}TEST_DESTINATION.part" ]
                """.trimIndent(),
                tempDirectory,
                mapOf(
                    "FAKE_CURL_LOG" to shellPath(tempDirectory.resolve("curl.log")),
                    "FAKE_SIGN_COUNT" to shellPath(tempDirectory.resolve("sign-count")),
                    "FAKE_DOWNLOAD_COUNT" to shellPath(tempDirectory.resolve("download-count")),
                    "FAKE_SLEEP_LOG" to shellPath(tempDirectory.resolve("sleep.log")),
                    "TEST_SIGN_ENDPOINT" to "https://im.qq.com/test-sign",
                    "TEST_STATIC_URL" to "https://qqdl.gtimg.cn/qqfile/QQNTV2/test/QQ-test_arm64.deb",
                    "TEST_QQ_PACKAGE" to "linuxqq",
                    "TEST_QQ_VERSION" to "3.2.36-55173",
                    "TEST_QQ_ARCH" to "arm64",
                ),
            )

            assertEquals(output.text, 0, output.exitCode)
            assertEquals(PAYLOAD, Files.readString(tempDirectory.resolve("QQ.deb")))
            val calls = Files.readAllLines(tempDirectory.resolve("curl.log"))
            val signatures = calls.filter { it.startsWith("sign|") }
            val downloads = calls.filter { it.startsWith("download|") }
            assertEquals(2, signatures.size)
            assertEquals(2, downloads.size)
            assertTrue(signatures[0].contains("|{\"url\":\"$TEST_TENCENT_STATIC_URL\"}|"))
            assertTrue(signatures[0].contains("Content-Type: application/json"))
            assertTrue(signatures[0].contains("x-oidb: {\"uint32_command\":\"0x9b8e\",\"uint32_service_type\":1}"))
            assertTrue(signatures[0].contains("Origin: https://im.qq.com"))
            assertTrue(signatures[0].contains("Referer: https://im.qq.com/"))
            assertTrue(downloads[0].contains("|$TEST_TENCENT_STATIC_URL?token=1|"))
            assertTrue(downloads[1].contains("|$TEST_TENCENT_STATIC_URL?token=2|"))
            assertTrue(downloads.all { it.endsWith("|1800") })
        } finally {
            tempDirectory.toFile().deleteRecursively()
        }
    }

    @Test
    fun tencentSignedUrlRejectsUnpinnedHostsPathsAndMissingQueries() {
        val output = runHelperScript(
            """
            TEST_STATIC_URL="https://qqdl.gtimg.cn/qqfile/QQNTV2/test/QQ-test_arm64.deb"
            is_valid_tencent_qq_signed_url "${'$'}TEST_STATIC_URL?token=valid" "${'$'}TEST_STATIC_URL"
            if is_valid_tencent_qq_signed_url "https://evil.example/QQ-test_arm64.deb?token=valid" "${'$'}TEST_STATIC_URL"; then exit 11; fi
            if is_valid_tencent_qq_signed_url "${'$'}TEST_STATIC_URL/other?token=valid" "${'$'}TEST_STATIC_URL"; then exit 12; fi
            if is_valid_tencent_qq_signed_url "${'$'}TEST_STATIC_URL" "${'$'}TEST_STATIC_URL"; then exit 13; fi
            if is_valid_tencent_qq_signed_url "${'$'}TEST_STATIC_URL?token=valid#fragment" "${'$'}TEST_STATIC_URL"; then exit 14; fi
            """.trimIndent(),
        )

        assertEquals(output.text, 0, output.exitCode)
    }

    @Test
    fun interruptedDpkgRecoveryUsesDomesticMirrorWithoutRemovingLocks() {
        val tempDirectory = Files.createTempDirectory("qq-apt-recovery")
        try {
            val binDirectory = Files.createDirectories(tempDirectory.resolve("bin"))
            Files.writeString(binDirectory.resolve("dpkg"), FAKE_DPKG_SCRIPT)
            Files.writeString(binDirectory.resolve("apt-get"), FAKE_APT_GET_SCRIPT)
            val dpkgDirectory = Files.createDirectories(tempDirectory.resolve("dpkg"))
            val lockFile = Files.createFile(dpkgDirectory.resolve("lock"))
            val sourcesFile = tempDirectory.resolve("sources.list")
            Files.writeString(sourcesFile, "deb [trusted=yes] https://mirrors.tuna.example/ubuntu-ports noble main\n")

            val output = runAptHelperScript(tempDirectory, """
                export PATH="${'$'}TEST_BIN_DIR:${'$'}PATH"
                DPKG_ADMINDIR="${'$'}TEST_DPKG_DIR"
                ELYMBOT_APT_STATE_DIR="${'$'}TEST_APT_STATE_DIR"
                ELYMBOT_APT_CACHE_DIR="${'$'}TEST_APT_CACHE_DIR"
                APT_SOURCES_FILE="${'$'}TEST_APT_SOURCES"
            export APT_SOURCES_FILE
                APT_PRIMARY_MIRROR="${'$'}TEST_PRIMARY_MIRROR"
                APT_FALLBACK_MIRROR="${'$'}TEST_FALLBACK_MIRROR"
                APT_CURRENT_MIRROR="${'$'}APT_PRIMARY_MIRROR"
                repair_dpkg_state
                [ -f "${'$'}DPKG_ADMINDIR/lock" ]
                """.trimIndent(),
                mapOf(
                    "TEST_DPKG_DIR" to shellPath(dpkgDirectory),
                    "TEST_APT_STATE_DIR" to shellPath(tempDirectory.resolve("apt-state")),
                    "TEST_APT_CACHE_DIR" to shellPath(tempDirectory.resolve("apt-cache")),
                    "TEST_APT_SOURCES" to shellPath(sourcesFile),
                    "TEST_APT_LOG" to shellPath(tempDirectory.resolve("apt.log")),
                    "TEST_DPKG_LOG" to shellPath(tempDirectory.resolve("dpkg.log")),
                    "TEST_DPKG_COUNT" to shellPath(tempDirectory.resolve("dpkg-count")),
                    "TEST_APT_UPDATE_COUNT" to shellPath(tempDirectory.resolve("apt-update-count")),
                    "TEST_PRIMARY_MIRROR" to "https://mirrors.tuna.example/ubuntu-ports",
                    "TEST_FALLBACK_MIRROR" to "https://mirrors.ustc.example/ubuntu-ports",
                ),
            )

            assertEquals(output.text, 0, output.exitCode)
            assertTrue(Files.exists(lockFile))
            assertTrue(Files.readString(sourcesFile).contains("https://mirrors.ustc.example/ubuntu-ports"))
            assertTrue(Files.readString(tempDirectory.resolve("apt.log")).contains("APT::Update::Error-Mode=any"))
            assertEquals(2, Files.readAllLines(tempDirectory.resolve("dpkg.log")).size)
            assertEquals(2, Files.readAllLines(tempDirectory.resolve("apt-update-count")).size)
        } finally {
            tempDirectory.toFile().deleteRecursively()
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
    fun startupResetsOnlyTheMsfPairAndPreservesTheFirstBackup() {
        val launcher = checkNotNull(javaClass.getResourceAsStream("/runtime/root_launcher.sh"))
            .bufferedReader().use { it.readText() }
        val helper = launcher.substringAfter("reset_msf_network_config() {").substringBefore("\n}")
        val result = runHelperScript(
            """
            reset_msf_network_config() {
            $helper
            }
            HOME="${'$'}TEST_TMP_DIR"
            reset_msf_network_config
            base="${'$'}HOME/.config/QQ/global/nt_data"
            mkdir -p "${'$'}base/MMKV"
            cd "${'$'}base"
            name=nt_mmkv_msf_united_config
            printf original > "MMKV/${'$'}name"
            printf keep > MMKV/other
            reset_msf_network_config
            test -s "MMKV/${'$'}name"
            printf checksum > "MMKV/${'$'}name.crc"
            cp() { command cp -- "${'$'}2" "${'$'}4"; return 1; }
            reset_msf_network_config
            unset -f cp
            test ! -e .elymbot-msf-backup
            test "${'$'}(cat "MMKV/${'$'}name")" = original
            test "${'$'}(cat "MMKV/${'$'}name.crc")" = checksum
            ln "MMKV/${'$'}name" shared
            reset_msf_network_config
            test "$(cat shared)" = original
            test -f "MMKV/${'$'}name" && test ! -s "MMKV/${'$'}name"
            test -f "MMKV/${'$'}name.crc" && test ! -s "MMKV/${'$'}name.crc"
            printf regenerated > "MMKV/${'$'}name"
            reset_msf_network_config
            test ! -s "MMKV/${'$'}name"
            test "${'$'}(cat ".elymbot-msf-backup/${'$'}name")" = original
            test "${'$'}(cat ".elymbot-msf-backup/${'$'}name.crc")" = checksum
            test "${'$'}(cat MMKV/other)" = keep
            """.trimIndent(),
        )
        assertEquals(result.text, 0, result.exitCode)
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
        maxTime: Int = 130,
        verify: (Path, ProcessOutput) -> Unit,
    ) {
        val tempDirectory = Files.createTempDirectory("qq-runtime-download")
        try {
            val binDirectory = Files.createDirectories(tempDirectory.resolve("bin"))
            Files.writeString(binDirectory.resolve("curl"), FAKE_CURL_SCRIPT)
            Files.writeString(binDirectory.resolve("sleep"), FAKE_SLEEP_SCRIPT)
            val prelude = when {
                seedCompletePart -> "printf '%s' \"${'$'}TEST_PAYLOAD\" > \"${'$'}TEST_DESTINATION.part\"\n"
                seedPartial -> "printf abc > \"${'$'}TEST_DESTINATION.part\"\n"
                else -> ""
            }
            val output = runHelperScript(
                """
                export PATH="${'$'}TEST_BIN_DIR:${'$'}PATH"
                chmod +x "${'$'}TEST_BIN_DIR/curl" "${'$'}TEST_BIN_DIR/sleep"
                TEST_DESTINATION="${'$'}TEST_TMP_DIR/destination"
                $prelude
                fetch_verified "${'$'}TEST_GITHUB_URL" "${'$'}TEST_DIGEST" "${'$'}TEST_DESTINATION" test-asset application/octet-stream "${'$'}TEST_GITEE_URL" $maxTime
                [ -f "${'$'}TEST_DESTINATION" ]
                """.trimIndent(),
                tempDirectory,
                mapOf(
                    "FAKE_CURL_MODE" to mode,
                    "FAKE_SLEEP_LOG" to shellPath(tempDirectory.resolve("sleep.log")),
                ),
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

    private fun runAptHelperScript(
        directory: Path,
        body: String,
        extraEnvironment: Map<String, String> = emptyMap(),
    ): ProcessOutput {
        val scriptFile = directory.resolve("apt-helper-test.sh")
        val script = """
            #!/usr/bin/env bash
            set -eu
            $APT_HELPER_SOURCE
            $body
        """.trimIndent() + "\n"
        Files.writeString(scriptFile, script)
        val process = ProcessBuilder(bashExecutable(), shellPath(scriptFile))
            .redirectErrorStream(true)
            .apply {
                environment().putAll(
                    mapOf(
                        "TEST_TMP_DIR" to shellPath(directory),
                        "TEST_BIN_DIR" to shellPath(directory.resolve("bin")),
                    ),
                )
                environment().putAll(extraEnvironment)
            }
            .start()
        val text = process.inputStream.bufferedReader().use { it.readText() }
        return ProcessOutput(process.waitFor(), text)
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
        const val TEST_TENCENT_STATIC_URL = "https://qqdl.gtimg.cn/qqfile/QQNTV2/test/QQ-test_arm64.deb"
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
        val APT_HELPER_SOURCE: String by lazy {
            val resource = QqRuntimeDownloadTest::class.java
                .getResourceAsStream("/runtime/root_launcher.sh")
                ?: throw AssertionError("QQ runtime launcher resource is missing")
            resource.bufferedReader(Charsets.UTF_8).use { reader ->
                val contents = reader.readText().replace("\r\n", "\n")
                contents.substringAfter("# >>> apt recovery helpers >>>\n")
                    .substringBefore("# <<< apt recovery helpers <<<")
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
              final-source-retry)
                if [ "${'$'}url" = "${'$'}TEST_GITHUB_URL" ]; then
                  printf '%s' "${'$'}{TEST_PAYLOAD:0:3}" > "${'$'}output"
                  printf '000'
                  exit 28
                fi
                if [ "${'$'}call_number" = 1 ]; then printf '000'; exit 28; fi
                [ "${'$'}url" = "${'$'}TEST_GITEE_URL" ] && [ "${'$'}resumed" = 1 ] && [ "${'$'}existing_size" = 3 ]
                printf '%s' "${'$'}{TEST_PAYLOAD:3}" >> "${'$'}output"
                printf '206'
                ;;
              final-source-fail)
                if [ "${'$'}url" = "${'$'}TEST_GITHUB_URL" ]; then
                  printf '%s' "${'$'}{TEST_PAYLOAD:0:3}" > "${'$'}output"
                  printf '000'
                  exit 28
                fi
                printf '000'
                exit 28
                ;;
              *)
                exit 90
                ;;
            esac
            exit 0
        """.trimIndent() + "\n"

        val FAKE_SLEEP_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            printf '%s\n' "${'$'}1" >> "${'$'}FAKE_SLEEP_LOG"
        """.trimIndent() + "\n"

        val FAKE_TENCENT_CURL_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            url=""
            output=""
            request_body=""
            request_method=""
            headers=""
            resumed=0
            max_time=""
            while [ "${'$'}#" -gt 0 ]; do
              case "${'$'}1" in
                --data-binary) request_body="${'$'}2"; shift 2 ;;
                --request|-X) request_method="${'$'}2"; shift 2 ;;
                -H) headers="${'$'}headers|${'$'}2"; shift 2 ;;
                -C) [ "${'$'}{2:-}" = "-" ] && resumed=1; shift 2 ;;
                -o|--output) output="${'$'}2"; shift 2 ;;
                --max-time) max_time="${'$'}2"; shift 2 ;;
                --connect-timeout|--proto|--proto-redir|--write-out) shift 2 ;;
                -fLsS|-L|-f|-l|-s|-S) shift ;;
                https://*) url="${'$'}1"; shift ;;
                *) shift ;;
              esac
            done
            if [ -n "${'$'}request_body" ]; then
              sign_count=0
              if [ -f "${'$'}FAKE_SIGN_COUNT" ]; then sign_count="${'$'}(cat "${'$'}FAKE_SIGN_COUNT")"; fi
              sign_count=${'$'}((sign_count + 1))
              printf '%s\n' "${'$'}sign_count" > "${'$'}FAKE_SIGN_COUNT"
              printf 'sign|%s|%s|%s|%s|%s\n' "${'$'}url" "${'$'}request_body" "${'$'}headers" "${'$'}request_method" "${'$'}max_time" >> "${'$'}FAKE_CURL_LOG"
              printf '{"data":{"url":"%s?token=%s"}}' "${'$'}TEST_STATIC_URL" "${'$'}sign_count"
              exit 0
            fi
            download_count=0
            if [ -f "${'$'}FAKE_DOWNLOAD_COUNT" ]; then download_count="${'$'}(cat "${'$'}FAKE_DOWNLOAD_COUNT")"; fi
            download_count=${'$'}((download_count + 1))
            printf '%s\n' "${'$'}download_count" > "${'$'}FAKE_DOWNLOAD_COUNT"
            existing_size=0
            if [ -f "${'$'}output" ]; then existing_size="${'$'}(wc -c < "${'$'}output")"; fi
            printf 'download|%s|%s|%s|%s\n' "${'$'}url" "${'$'}resumed" "${'$'}existing_size" "${'$'}max_time" >> "${'$'}FAKE_CURL_LOG"
            mkdir -p "${'$'}(dirname "${'$'}output")"
            if [ "${'$'}download_count" = 1 ]; then
              printf '%s' "${'$'}{TEST_PAYLOAD:0:5}" > "${'$'}output"
              printf '000'
              exit 28
            fi
            [ "${'$'}url" = "${'$'}TEST_STATIC_URL?token=2" ]
            [ "${'$'}resumed" = 1 ]
            [ "${'$'}existing_size" = 5 ]
            printf '%s' "${'$'}{TEST_PAYLOAD:5}" >> "${'$'}output"
            printf '206'
            exit 0
        """.trimIndent() + "\n"

        val FAKE_JQ_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            case "${'$'}1" in
              -cn)
                printf '{"url":"%s"}' "${'$'}4"
                ;;
              -er)
                input="${'$'}(cat)"
                printf '%s\n' "${'$'}input" | sed -n 's/.*"url":"\([^"]*\)".*/\1/p'
                ;;
              *) exit 2 ;;
            esac
        """.trimIndent() + "\n"

        val FAKE_DPKG_DEB_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            [ "${'$'}1" = -f ]
            shift 2
            case "${'$'}1" in
              Package) printf '%s\n' "${'$'}TEST_QQ_PACKAGE" ;;
              Version) printf '%s\n' "${'$'}TEST_QQ_VERSION" ;;
              Architecture) printf '%s\n' "${'$'}TEST_QQ_ARCH" ;;
              *) exit 2 ;;
            esac
        """.trimIndent() + "\n"

        val FAKE_DPKG_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            count=0
            if [ -f "${'$'}TEST_DPKG_COUNT" ]; then count="${'$'}(cat "${'$'}TEST_DPKG_COUNT")"; fi
            count=${'$'}((count + 1))
            printf '%s\n' "${'$'}count" > "${'$'}TEST_DPKG_COUNT"
            printf '%s\n' "${'$'}*" >> "${'$'}TEST_DPKG_LOG"
            if [ "${'$'}count" = 1 ]; then exit 1; fi
        """.trimIndent() + "\n"

        val FAKE_APT_GET_SCRIPT = """
            #!/usr/bin/env bash
            set -eu
            action=""
            for argument in "${'$'}@"; do
              case "${'$'}argument" in update|install) action="${'$'}argument" ;; esac
            done
            printf '%s|%s\n' "${'$'}*" "${'$'}(cat "${'$'}APT_SOURCES_FILE")" >> "${'$'}TEST_APT_LOG"
            if [ "${'$'}action" = update ]; then
              count=0
              if [ -f "${'$'}TEST_APT_UPDATE_COUNT" ]; then count="${'$'}(cat "${'$'}TEST_APT_UPDATE_COUNT")"; fi
              count=${'$'}((count + 1))
              printf '%s\n' "${'$'}count" >> "${'$'}TEST_APT_UPDATE_COUNT"
              if [ "${'$'}count" = 1 ]; then exit 100; fi
            fi
        """.trimIndent() + "\n"
    }
}
