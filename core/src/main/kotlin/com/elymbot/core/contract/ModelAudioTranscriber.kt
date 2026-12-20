package com.elymbot.core.contract

/** Optional capability of the selected model gateway. No separate service is selected. */
interface ModelAudioTranscriber {
    /**
     * Transcribes one bounded audio block using only the selected model. Returns null
     * when the format, service or response is unavailable. An empty string denotes
     * a successful response with no intelligible speech. Cancellation propagates.
     * Callers must authorize the source before passing audio to this interface.
     */
    suspend fun transcribe(model: ModelReference, audio: ByteArray, format: ModelAudioFormat): String?

    companion object {
        const val MAX_BLOCK_BYTES = 4 * 1024 * 1024
    }
}

enum class ModelAudioFormat { WAV, MP3 }
