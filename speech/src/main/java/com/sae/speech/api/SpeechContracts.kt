package com.sae.speech.api

enum class SpeechEngineState {
    UNINITIALIZED,
    INITIALIZING,
    READY,
    LISTENING,
    PROCESSING,
    ERROR
}

data class EngineCapabilities(
    val engineId: String,
    val displayName: String,
    val supportedModelFormats: List<String>,
    val requiredFiles: List<String>,
    val sampleRateHz: Int = 16000,
    val supportedLanguages: List<String> = listOf("en"),
    val supportsStreamingPartials: Boolean = true,
    val isOfflineCapable: Boolean = true,
    val usesExternalAudioCapture: Boolean = true,
    val requiresLocalModel: Boolean = true
)

data class SpeechConfig(
    val modelDirectoryPath: String,
    val sampleRateHz: Int = 16000,
    val numThreads: Int = 2,
    val provider: String = "cpu",
    val modelType: String = "zipformer",
    val enableEndpoint: Boolean = true,
    val extraOptions: Map<String, String> = emptyMap()
)

sealed class SpeechError(
    open val message: String,
    open val recoverable: Boolean = true
) {
    data class PermissionDenied(
        override val message: String = "Microphone permission is required for speech recognition."
    ) : SpeechError(message, recoverable = true)

    data class EngineUnavailable(
        override val message: String
    ) : SpeechError(message, recoverable = true)

    data class ModelMissingOrInvalid(
        override val message: String
    ) : SpeechError(message, recoverable = true)

    data class AudioCaptureFailed(
        override val message: String
    ) : SpeechError(message, recoverable = true)

    data class RecognitionFailed(
        override val message: String
    ) : SpeechError(message, recoverable = true)
}

interface SpeechListener {
    fun onStateChanged(state: SpeechEngineState)
    fun onPartialResult(text: String)
    fun onFinalResult(text: String)
    fun onError(error: SpeechError)
}

interface SpeechEngine {
    val capabilities: EngineCapabilities

    suspend fun initialize(config: SpeechConfig): Result<Unit>

    fun startListening()

    fun acceptAudioSamples(samples: FloatArray, sampleRateHz: Int)

    fun stopListening()

    fun cancelListening()

    fun release()

    fun setListener(listener: SpeechListener?)
}

interface SpeechEngineFactory {
    val engineId: String
        get() = capabilities.engineId

    val capabilities: EngineCapabilities

    fun isRuntimeAvailable(): Boolean

    fun runtimeStatusSummary(): String

    fun create(): SpeechEngine
}
