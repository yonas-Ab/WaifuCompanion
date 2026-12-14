package com.sae.speech.android

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import com.sae.speech.api.EngineCapabilities
import com.sae.speech.api.SpeechConfig
import com.sae.speech.api.SpeechEngine
import com.sae.speech.api.SpeechEngineFactory
import com.sae.speech.api.SpeechEngineState
import com.sae.speech.api.SpeechError
import com.sae.speech.api.SpeechListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Built-in Android SpeechRecognizer adapter.
 * - Runs all SpeechRecognizer calls on the main UI looper as required by Android.
 * - Emits partial results strictly for local preview (never triggers final submission).
 * - Emits final transcripts exclusively from RecognitionListener.onResults().
 */
class AndroidBuiltInSpeechEngine(
    private val context: Context
) : SpeechEngine {

    override val capabilities: EngineCapabilities = CAPABILITIES

    private val mainHandler = Handler(Looper.getMainLooper())
    private var listener: SpeechListener? = null
    private var recognizer: SpeechRecognizer? = null
    private var isListeningActive = false
    private var isCancelled = false

    override fun setListener(listener: SpeechListener?) {
        this.listener = listener
    }

    override suspend fun initialize(config: SpeechConfig): Result<Unit> = withContext(Dispatchers.Main.immediate) {
        listener?.onStateChanged(SpeechEngineState.INITIALIZING)
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            val err = SpeechError.EngineUnavailable(
                "Built-in Android speech recognition service is unavailable on this device."
            )
            listener?.onStateChanged(SpeechEngineState.ERROR)
            listener?.onError(err)
            return@withContext Result.failure(IllegalStateException(err.message))
        }

        if (recognizer == null) {
            recognizer = createRecognizer()
        }
        listener?.onStateChanged(SpeechEngineState.READY)
        Result.success(Unit)
    }

    override fun startListening() {
        runOnMain {
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                listener?.onError(
                    SpeechError.EngineUnavailable("Built-in Android speech service is unavailable.")
                )
                return@runOnMain
            }

            if (recognizer == null) {
                recognizer = createRecognizer()
            }

            val rec = recognizer ?: run {
                listener?.onError(SpeechError.EngineUnavailable("Failed to create SpeechRecognizer."))
                return@runOnMain
            }

            isCancelled = false
            isListeningActive = true

            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(
                    RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                    RecognizerIntent.LANGUAGE_MODEL_FREE_FORM
                )
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 700)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700)
                putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 300)
                putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            }

            try {
                listener?.onStateChanged(SpeechEngineState.LISTENING)
                rec.startListening(intent)
            } catch (ex: Exception) {
                isListeningActive = false
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(
                    SpeechError.RecognitionFailed(ex.localizedMessage ?: "Failed to start Android STT.")
                )
            }
        }
    }

    override fun acceptAudioSamples(samples: FloatArray, sampleRateHz: Int) {
        // Android SpeechRecognizer manages microphone capture internally.
    }

    override fun stopListening() {
        runOnMain {
            if (!isListeningActive) return@runOnMain
            listener?.onStateChanged(SpeechEngineState.PROCESSING)
            try {
                recognizer?.stopListening()
            } catch (ex: Exception) {
                isListeningActive = false
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(
                    SpeechError.RecognitionFailed(ex.localizedMessage ?: "Failed to stop Android STT.")
                )
            }
        }
    }

    override fun cancelListening() {
        runOnMain {
            isCancelled = true
            isListeningActive = false
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            listener?.onStateChanged(
                if (recognizer != null) SpeechEngineState.READY else SpeechEngineState.UNINITIALIZED
            )
        }
    }

    override fun release() {
        runOnMain {
            isCancelled = true
            isListeningActive = false
            try {
                recognizer?.cancel()
            } catch (_: Exception) {
            }
            try {
                recognizer?.destroy()
            } catch (_: Exception) {
            }
            recognizer = null
            listener?.onStateChanged(SpeechEngineState.UNINITIALIZED)
        }
    }

    private fun createRecognizer(): SpeechRecognizer {
        return SpeechRecognizer.createSpeechRecognizer(context.applicationContext).apply {
            setRecognitionListener(recognitionListener)
        }
    }

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private val recognitionListener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() = Unit
        override fun onRmsChanged(rmsdB: Float) = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() {
            if (!isCancelled && isListeningActive) {
                listener?.onStateChanged(SpeechEngineState.PROCESSING)
            }
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (isCancelled) return
            val partial = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (partial.isNotEmpty()) {
                listener?.onPartialResult(partial)
            }
        }

        override fun onResults(results: Bundle?) {
            isListeningActive = false
            if (isCancelled) return
            val finalText = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            listener?.onStateChanged(SpeechEngineState.READY)
            listener?.onFinalResult(finalText)
        }

        override fun onError(error: Int) {
            val wasActive = isListeningActive
            isListeningActive = false
            if (isCancelled || !wasActive) return

            if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                try {
                    recognizer?.destroy()
                } catch (_: Exception) {
                }
                recognizer = null
            }

            val mapped = when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS ->
                    SpeechError.PermissionDenied("Microphone permission is required for Android STT.")
                SpeechRecognizer.ERROR_AUDIO ->
                    SpeechError.AudioCaptureFailed("Microphone audio capture error.")
                SpeechRecognizer.ERROR_NO_MATCH,
                SpeechRecognizer.ERROR_SPEECH_TIMEOUT ->
                    SpeechError.RecognitionFailed("No speech detected. Hold and speak clearly.")
                SpeechRecognizer.ERROR_NETWORK,
                SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                    SpeechError.RecognitionFailed("Speech service network error. Check internet or offline voice pack.")
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY ->
                    SpeechError.RecognitionFailed("Speech service was busy. Try holding again.")
                SpeechRecognizer.ERROR_CLIENT ->
                    SpeechError.RecognitionFailed("Speech recognizer stopped before receiving audio.")
                else ->
                    SpeechError.RecognitionFailed("Android STT error (code $error).")
            }
            listener?.onStateChanged(SpeechEngineState.ERROR)
            listener?.onError(mapped)
        }

        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    companion object {
        val CAPABILITIES = EngineCapabilities(
            engineId = "android-builtin-stt",
            displayName = "Android Built-in STT",
            supportedModelFormats = listOf("android-speech-recognizer"),
            requiredFiles = emptyList(),
            sampleRateHz = 16000,
            supportedLanguages = listOf("en"),
            supportsStreamingPartials = true,
            isOfflineCapable = false,
            usesExternalAudioCapture = false,
            requiresLocalModel = false
        )
    }
}

class AndroidBuiltInSpeechEngineFactory(
    private val context: Context
) : SpeechEngineFactory {
    private val appContext = context.applicationContext

    override val capabilities: EngineCapabilities = AndroidBuiltInSpeechEngine.CAPABILITIES

    override fun isRuntimeAvailable(): Boolean =
        SpeechRecognizer.isRecognitionAvailable(appContext)

    override fun runtimeStatusSummary(): String {
        return if (isRuntimeAvailable()) {
            "Built-in Android SpeechRecognizer ready"
        } else {
            "System speech recognition service unavailable"
        }
    }

    override fun create(): SpeechEngine = AndroidBuiltInSpeechEngine(appContext)
}
