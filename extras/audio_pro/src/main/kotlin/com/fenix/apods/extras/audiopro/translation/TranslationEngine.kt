package com.fenix.apods.extras.audiopro.translation

import androidx.compose.runtime.Immutable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

enum class TranslationBackend(val label: String) {
    AUTO("Auto"),
    GEMINI_LIVE("Gemini Live"),
    OFFLINE_MLKIT("Offline ML Kit")
}

enum class TranslationChannel {
    LISTEN_TO_AIRPODS,
    SPEAK_TO_PHONE_SPEAKER
}

@Immutable
data class TranslationLanguage(
    val code: String,
    val displayName: String,
    val bcp47Tag: String
)

val SUPPORTED_TRANSLATION_LANGUAGES: List<TranslationLanguage> = listOf(
    TranslationLanguage("en", "English", "en-US"),
    TranslationLanguage("es", "Spanish", "es-ES"),
    TranslationLanguage("fr", "French", "fr-FR"),
    TranslationLanguage("de", "German", "de-DE"),
    TranslationLanguage("it", "Italian", "it-IT"),
    TranslationLanguage("pt", "Portuguese", "pt-PT"),
    TranslationLanguage("ja", "Japanese", "ja-JP"),
    TranslationLanguage("ko", "Korean", "ko-KR"),
    TranslationLanguage("zh", "Chinese", "zh-CN"),
    TranslationLanguage("ar", "Arabic", "ar-SA"),
    TranslationLanguage("hi", "Hindi", "hi-IN"),
    TranslationLanguage("ru", "Russian", "ru-RU")
)

@Immutable
data class TranslationConfig(
    val sourceLang: String = "en",
    val targetLang: String = "es",
    val backend: TranslationBackend = TranslationBackend.AUTO,
    val twoWayEnabled: Boolean = true
)

@Immutable
data class TranscriptTurn(
    val id: String,
    val channel: TranslationChannel,
    val sourceText: String,
    val translatedText: String,
    val timestampMs: Long
)

data class TranslatedAudioChunk(
    val channel: TranslationChannel,
    val pcm16Bytes: ByteArray,
    val sampleRateHz: Int
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TranslatedAudioChunk) return false
        return channel == other.channel &&
            sampleRateHz == other.sampleRateHz &&
            pcm16Bytes.contentEquals(other.pcm16Bytes)
    }

    override fun hashCode(): Int {
        var result = channel.hashCode()
        result = 31 * result + pcm16Bytes.contentHashCode()
        result = 31 * result + sampleRateHz
        return result
    }
}

@Immutable
data class TranslationEngineStatus(
    val message: String,
    val isError: Boolean = false,
    val isDownloadingModel: Boolean = false
)

/**
 * Bidirectional streaming speech translation backend abstraction implemented by
 * [GeminiLiveTranslationEngine] and [OfflineMlKitTranslationEngine].
 */
interface TranslationEngine {
    val transcripts: Flow<TranscriptTurn>
    val translatedAudio: Flow<TranslatedAudioChunk>
    val statuses: Flow<TranslationEngineStatus>
        get() = emptyFlow()

    suspend fun startSession(config: TranslationConfig): Boolean
    suspend fun feedListenPcm(pcm16kBytes: ByteArray)
    suspend fun feedSpeakPcm(pcm16kBytes: ByteArray)
    suspend fun finishTurn(channel: TranslationChannel) {}
    suspend fun stopSession()
}
