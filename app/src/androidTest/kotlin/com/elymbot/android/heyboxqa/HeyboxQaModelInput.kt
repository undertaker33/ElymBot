package com.elymbot.android.heyboxqa

import android.content.Context
import com.elymbot.android.ui.ElymBotUiService
import com.elymbot.android.ui.ModelChoice
import com.elymbot.android.ui.ModelRole
import com.elymbot.android.ui.ModelServiceDraft
import java.io.File
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject

/** A one-use, app-private input for the isolated QA proxy. Never contains an upstream credential. */
internal class HeyboxQaModelInput private constructor(private val baseUrl: String, private val token: String) {
    override fun toString() = "HeyboxQaModelInput(redacted)"

    suspend fun <T> withModel(
        ui: ElymBotUiService,
        onCleanupFailure: () -> Unit = { error("QA model cleanup failed") },
        block: suspend () -> T,
    ): T {
        val previous = ui.models.first()
        check(previous.services.isEmpty() && previous.text == null && previous.vision == null) {
            "The isolated QA app must have no model configuration"
        }
        val id = "t04-45-qa-${UUID.randomUUID()}"
        val choice = ModelChoice(id, MODEL)
        try {
            ui.saveModelService(ModelServiceDraft(id = id, provider = "QA proxy", name = "T04.45 QA",
                baseUrl = baseUrl, apiKey = token, modelId = MODEL))
            val staged = withTimeout(15_000) { ui.models.first { model -> model.services.any { it.id == id } } }
            check(staged.text == null && staged.vision == null && staged.services.all { it.id == id }) {
                "The QA model configuration changed"
            }
            ui.setModel(ModelRole.Text, choice)
            withTimeout(15_000) { ui.models.first { it.text == choice } }
            return block()
        } finally {
            withContext(NonCancellable) {
                // Deleting this service also removes only its own assignments.
                try {
                    ui.deleteModelService(id)
                } catch (_: Throwable) {
                    onCleanupFailure()
                }
            }
        }
    }

    companion object {
        const val MODEL = "gpt-6.1-terra"
        private const val MAX_BYTES = 1024
        private val URL = Regex("http://127[.]0[.]0[.]1:([1-9][0-9]{3,4})/v1")
        private val TOKEN = Regex("qa_[A-Za-z0-9_-]{43,100}")

        /** Removes the reserved input if a selected QA read fails before consuming it. */
        fun discard(context: Context) {
            val parent = File(context.filesDir.canonicalFile, "t04-45-heybox-qa")
            val file = File(parent, "model-proxy.json")
            check(parent.canonicalFile == parent && file.canonicalFile == file) { "Invalid QA input path" }
            if (file.exists()) check(file.isFile && file.delete()) { "QA input cleanup failed" }
            parent.delete()
        }

        fun consume(context: Context): HeyboxQaModelInput {
            val parent = File(context.filesDir.canonicalFile, "t04-45-heybox-qa")
            val file = File(parent, "model-proxy.json")
            check(parent.canonicalFile == parent && file.canonicalFile == file && file.isFile) {
                "The private QA proxy input is missing or invalid"
            }
            val bytes = try {
                check(file.length() in 1..MAX_BYTES.toLong()) { "Invalid private QA proxy input size" }
                file.inputStream().use { input ->
                    val buffer = ByteArray(MAX_BYTES + 1)
                    var size = 0
                    while (size < buffer.size) {
                        val count = input.read(buffer, size, buffer.size - size)
                        if (count < 0) break
                        size += count
                    }
                    if (size !in 1..MAX_BYTES) {
                        buffer.fill(0)
                        error("Invalid private QA proxy input size")
                    }
                    buffer.copyOf(size).also { buffer.fill(0) }
                }
            } catch (_: Exception) {
                error("The private QA proxy input could not be read")
            } finally {
                check(file.delete()) { "The private QA proxy input could not be removed" }
                parent.delete()
            }
            return try { parse(bytes) } finally { bytes.fill(0) }
        }

        /** Parsing failures never include the input or a JSON parser exception. */
        internal fun parse(bytes: ByteArray): HeyboxQaModelInput {
            if (bytes.size !in 1..MAX_BYTES) error("Invalid private QA proxy input")
            return try {
                val json = JSONObject(bytes.toString(Charsets.UTF_8))
                require(json.keys().asSequence().toSet() == setOf("baseUrl", "token"))
                val base = json.getString("baseUrl")
                val token = json.getString("token")
                val port = URL.matchEntire(base)?.groupValues?.get(1)?.toIntOrNull()
                require(port != null && port in 1024..65535 && TOKEN.matches(token))
                HeyboxQaModelInput(base, token)
            } catch (_: Exception) {
                error("Invalid private QA proxy input")
            }
        }
    }
}
