package com.sae.speech.sherpa

import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.sae.speech.api.EngineCapabilities
import com.sae.speech.api.SpeechConfig
import com.sae.speech.api.SpeechEngine
import com.sae.speech.api.SpeechEngineFactory
import com.sae.speech.api.SpeechEngineState
import com.sae.speech.api.SpeechError
import com.sae.speech.api.SpeechListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Offline streaming Zipformer adapter backed by Sherpa-ONNX (`com.k2fsa.sherpa.onnx.OnlineRecognizer`).
 * Processes 16 kHz mono PCM float audio in real time, emits partial previews, and finalizes chunks
 * quickly on endpoint (~700ms pause) or when Hold-to-Talk is released.
 */
class SherpaOnnxSpeechEngine : SpeechEngine {

    override val capabilities: EngineCapabilities = CAPABILITIES

    private var listener: SpeechListener? = null
    private var recognizer: OnlineRecognizer? = null
    private var activeStream: OnlineStream? = null
    private var activeConfig: SpeechConfig? = null
    private var lastPartialText: String = ""
    private val lock = Any()

    override fun setListener(listener: SpeechListener?) {
        this.listener = listener
    }

    override suspend fun initialize(config: SpeechConfig): Result<Unit> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            listener?.onStateChanged(SpeechEngineState.INITIALIZING)

            if (!isRuntimeClassAvailable()) {
                val err = SpeechError.EngineUnavailable(
                    "Sherpa-ONNX native runtime is unavailable on this device."
                )
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(err)
                return@withContext Result.failure(IllegalStateException(err.message))
            }

            val modelDir = File(config.modelDirectoryPath)
            if (!modelDir.exists() || !modelDir.isDirectory) {
                val err = SpeechError.ModelMissingOrInvalid(
                    "No active Zipformer model directory found. Import or download a Sherpa-ONNX model first."
                )
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(err)
                return@withContext Result.failure(IllegalStateException(err.message))
            }

            val resolved = resolveTransducerFiles(modelDir)
            if (resolved == null) {
                val err = SpeechError.ModelMissingOrInvalid(
                    "Model folder is missing required files (tokens.txt, encoder*.onnx, decoder*.onnx, joiner*.onnx)."
                )
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(err)
                return@withContext Result.failure(IllegalStateException(err.message))
            }

            // Skip re-creating recognizer if already loaded for the exact same model config
            if (recognizer != null && activeConfig == config) {
                listener?.onStateChanged(SpeechEngineState.READY)
                return@withContext Result.success(Unit)
            }

            releaseInternal()

            val transducer = OnlineTransducerModelConfig(
                encoder = resolved.encoder.absolutePath,
                decoder = resolved.decoder.absolutePath,
                joiner = resolved.joiner.absolutePath
            )
            val featConfig = FeatureConfig(
                sampleRate = config.sampleRateHz,
                featureDim = 80
            )
            val endpointConfig = EndpointConfig(
                rule1 = EndpointRule(
                    mustContainNonSilence = false,
                    minTrailingSilence = 2.4f,
                    minUtteranceLength = 0.0f
                ),
                rule2 = EndpointRule(
                    mustContainNonSilence = true,
                    minTrailingSilence = 0.7f,
                    minUtteranceLength = 0.0f
                ),
                rule3 = EndpointRule(
                    mustContainNonSilence = false,
                    minTrailingSilence = 0.0f,
                    minUtteranceLength = 20.0f
                )
            )

            // Prefer auto-detect ("") first, then fall back to zipformer2 / zipformer if ONNX metadata lacks model_type.
            val candidateTypes = listOf(config.modelType, "", "zipformer2", "zipformer").distinct()
            var lastError: Throwable? = null

            for (modelType in candidateTypes) {
                try {
                    val modelConfig = OnlineModelConfig(
                        transducer = transducer,
                        tokens = resolved.tokens.absolutePath,
                        numThreads = config.numThreads.coerceIn(1, 4),
                        debug = false,
                        provider = config.provider,
                        modelType = modelType
                    )
                    val recognizerConfig = OnlineRecognizerConfig(
                        featConfig = featConfig,
                        modelConfig = modelConfig,
                        enableEndpoint = config.enableEndpoint,
                        endpointConfig = endpointConfig,
                        decodingMethod = "greedy_search"
                    )
                    val instance = OnlineRecognizer(
                        assetManager = null,
                        config = recognizerConfig
                    )
                    recognizer = instance
                    activeConfig = config
                    listener?.onStateChanged(SpeechEngineState.READY)
                    return@withContext Result.success(Unit)
                } catch (ex: Throwable) {
                    lastError = ex
                }
            }

            releaseInternal()
            val err = SpeechError.RecognitionFailed(
                "Failed to initialize Sherpa-ONNX recognizer: ${lastError?.cause?.message ?: lastError?.message}"
            )
            listener?.onStateChanged(SpeechEngineState.ERROR)
            listener?.onError(err)
            return@withContext Result.failure(lastError ?: IllegalStateException(err.message))
        }
    }

    override fun startListening() {
        synchronized(lock) {
            val rec = recognizer
            if (rec == null) {
                listener?.onError(
                    SpeechError.EngineUnavailable("Speech engine is not initialized.")
                )
                return
            }
            releaseStreamInternal()
            lastPartialText = ""
            activeStream = rec.createStream()
            listener?.onStateChanged(SpeechEngineState.LISTENING)
        }
    }

    override fun acceptAudioSamples(samples: FloatArray, sampleRateHz: Int) {
        synchronized(lock) {
            val rec = recognizer ?: return
            val stream = activeStream ?: return
            try {
                stream.acceptWaveform(samples = samples, sampleRate = sampleRateHz)
                while (rec.isReady(stream)) {
                    rec.decode(stream)
                }

                val text = rec.getResult(stream).text.trim()
                if (rec.isEndpoint(stream)) {
                    rec.reset(stream)
                    lastPartialText = ""
                    if (text.isNotEmpty()) {
                        listener?.onFinalResult(text)
                    } else {
                        listener?.onPartialResult("")
                    }
                } else if (text != lastPartialText) {
                    lastPartialText = text
                    listener?.onPartialResult(text)
                }
            } catch (ex: Throwable) {
                listener?.onError(
                    SpeechError.RecognitionFailed(ex.cause?.message ?: ex.message ?: "Decode error")
                )
            }
        }
    }

    override fun stopListening() {
        synchronized(lock) {
            val rec = recognizer
            val stream = activeStream
            if (rec == null || stream == null) {
                listener?.onStateChanged(SpeechEngineState.READY)
                return
            }
            listener?.onStateChanged(SpeechEngineState.PROCESSING)
            try {
                stream.inputFinished()
                while (rec.isReady(stream)) {
                    rec.decode(stream)
                }
                val finalText = rec.getResult(stream).text.ifBlank { lastPartialText }.trim()
                releaseStreamInternal()
                lastPartialText = ""
                listener?.onStateChanged(SpeechEngineState.READY)
                listener?.onFinalResult(finalText)
            } catch (ex: Throwable) {
                releaseStreamInternal()
                lastPartialText = ""
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(
                    SpeechError.RecognitionFailed(ex.cause?.message ?: ex.message ?: "Finalization error")
                )
            }
        }
    }

    override fun cancelListening() {
        synchronized(lock) {
            releaseStreamInternal()
            lastPartialText = ""
            listener?.onStateChanged(
                if (recognizer != null) SpeechEngineState.READY else SpeechEngineState.UNINITIALIZED
            )
        }
    }

    override fun release() {
        synchronized(lock) {
            releaseInternal()
            listener?.onStateChanged(SpeechEngineState.UNINITIALIZED)
        }
    }

    private fun releaseStreamInternal() {
        activeStream?.let { stream ->
            try {
                stream.release()
            } catch (_: Throwable) {
            }
        }
        activeStream = null
    }

    private fun releaseInternal() {
        releaseStreamInternal()
        recognizer?.let { rec ->
            try {
                rec.release()
            } catch (_: Throwable) {
            }
        }
        recognizer = null
        activeConfig = null
        lastPartialText = ""
    }

    private data class ResolvedTransducerFiles(
        val tokens: File,
        val encoder: File,
        val decoder: File,
        val joiner: File
    )

    private fun resolveTransducerFiles(dir: File): ResolvedTransducerFiles? {
        val files = dir.walkTopDown()
            .maxDepth(2)
            .filter { it.isFile && it.length() > 0L }
            .toList()
        val tokens = files.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) } ?: return null
        val encoder = findPreferredOnnx(files, "encoder") ?: return null
        val decoder = findPreferredOnnx(files, "decoder") ?: return null
        val joiner = findPreferredOnnx(files, "joiner") ?: return null
        return ResolvedTransducerFiles(tokens, encoder, decoder, joiner)
    }

    private fun findPreferredOnnx(files: List<File>, prefix: String): File? {
        val matches = files.filter {
            it.name.startsWith(prefix, ignoreCase = true) && it.name.endsWith(".onnx", ignoreCase = true)
        }
        // Prefer int8 quantized models for mobile RAM/speed when both int8 and fp32 exist
        return matches.firstOrNull { it.name.contains(".int8.", ignoreCase = true) }
            ?: matches.firstOrNull()
    }

    companion object {
        val CAPABILITIES = EngineCapabilities(
            engineId = "sherpa-onnx-zipformer",
            displayName = "Sherpa-ONNX Streaming Zipformer",
            supportedModelFormats = listOf("sherpa-onnx-transducer"),
            requiredFiles = listOf("tokens.txt", "encoder*.onnx", "decoder*.onnx", "joiner*.onnx"),
            sampleRateHz = 16000,
            supportedLanguages = listOf("en"),
            supportsStreamingPartials = true,
            isOfflineCapable = true
        )

        fun isRuntimeClassAvailable(): Boolean {
            return try {
                Class.forName("com.k2fsa.sherpa.onnx.OnlineRecognizer")
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}

class SherpaOnnxEngineFactory : SpeechEngineFactory {
    override val capabilities: EngineCapabilities = SherpaOnnxSpeechEngine.CAPABILITIES

    override fun isRuntimeAvailable(): Boolean = SherpaOnnxSpeechEngine.isRuntimeClassAvailable()

    override fun runtimeStatusSummary(): String {
        return if (isRuntimeAvailable()) {
            "Sherpa-ONNX native runtime ready"
        } else {
            "Sherpa-ONNX native runtime unavailable"
        }
    }

    override fun create(): SpeechEngine = SherpaOnnxSpeechEngine()
}
