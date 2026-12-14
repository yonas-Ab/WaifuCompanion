package com.sae.speech.sherpa

import android.content.res.AssetManager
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
import java.lang.reflect.Method

/**
 * Adapter for Sherpa-ONNX streaming Zipformer recognition (`com.k2fsa.sherpa.onnx.OnlineRecognizer`).
 *
 * When `sherpa-onnx-*.aar` (from SaeSTT-Android or k2-fsa/sherpa-onnx releases) is placed in
 * `speech/libs/`, this adapter invokes `OnlineRecognizer` and `OnlineStream` directly against
 * model files stored in app private storage. When the AAR is not yet bundled, `initialize()`
 * reports an explicit `EngineUnavailable` error without substituting fake recognition.
 */
class SherpaOnnxSpeechEngine : SpeechEngine {

    override val capabilities: EngineCapabilities = CAPABILITIES

    private var listener: SpeechListener? = null
    private var recognizer: Any? = null
    private var activeStream: Any? = null
    private var activeConfig: SpeechConfig? = null
    private var lastPartialText: String = ""
    private val lock = Any()

    // Cached reflected methods on OnlineRecognizer & OnlineStream
    private var createStreamMethod: Method? = null
    private var isReadyMethod: Method? = null
    private var decodeMethod: Method? = null
    private var getResultMethod: Method? = null
    private var isEndpointMethod: Method? = null
    private var resetMethod: Method? = null
    private var releaseRecognizerMethod: Method? = null
    private var acceptWaveformMethod: Method? = null
    private var acceptWaveformSampleRateFirst: Boolean = false
    private var inputFinishedMethod: Method? = null
    private var releaseStreamMethod: Method? = null

    override fun setListener(listener: SpeechListener?) {
        this.listener = listener
    }

    override suspend fun initialize(config: SpeechConfig): Result<Unit> = withContext(Dispatchers.IO) {
        synchronized(lock) {
            listener?.onStateChanged(SpeechEngineState.INITIALIZING)

            if (!isRuntimeClassAvailable()) {
                val err = SpeechError.EngineUnavailable(
                    "Sherpa-ONNX runtime AAR is not bundled yet. Place sherpa-onnx-*.aar in speech/libs/ and rebuild."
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

            return@withContext try {
                val recognizerClass = Class.forName(CLASS_ONLINE_RECOGNIZER)
                val recognizerConfigClass = Class.forName(CLASS_ONLINE_RECOGNIZER_CONFIG)
                val modelConfigClass = Class.forName(CLASS_ONLINE_MODEL_CONFIG)
                val transducerClass = Class.forName(CLASS_ONLINE_TRANSDUCER_CONFIG)
                val featConfigClass = Class.forName(CLASS_FEATURE_CONFIG)

                val transducer = transducerClass.getDeclaredConstructor().newInstance().apply {
                    invokeSetter(this, "setEncoder", resolved.encoder.absolutePath)
                    invokeSetter(this, "setDecoder", resolved.decoder.absolutePath)
                    invokeSetter(this, "setJoiner", resolved.joiner.absolutePath)
                }

                val modelConfig = modelConfigClass.getDeclaredConstructor().newInstance().apply {
                    invokeSetter(this, "setTransducer", transducer)
                    invokeSetter(this, "setTokens", resolved.tokens.absolutePath)
                    invokeSetter(this, "setNumThreads", config.numThreads.coerceIn(1, 4))
                    invokeSetter(this, "setProvider", config.provider)
                    invokeSetter(this, "setModelType", config.modelType)
                }

                val featConfig = featConfigClass.getDeclaredConstructor().newInstance().apply {
                    invokeSetter(this, "setSampleRate", config.sampleRateHz)
                    invokeSetter(this, "setFeatureDim", 80)
                }

                val recognizerConfig = recognizerConfigClass.getDeclaredConstructor().newInstance().apply {
                    invokeSetter(this, "setFeatConfig", featConfig)
                    invokeSetter(this, "setModelConfig", modelConfig)
                    invokeSetter(this, "setEnableEndpoint", config.enableEndpoint)
                }

                val ctor = recognizerClass.constructors.firstOrNull { c ->
                    c.parameterTypes.size == 2 &&
                        c.parameterTypes[0] == AssetManager::class.java &&
                        c.parameterTypes[1] == recognizerConfigClass
                } ?: recognizerClass.constructors.firstOrNull { c ->
                    c.parameterTypes.size == 1 && c.parameterTypes[0] == recognizerConfigClass
                } ?: throw IllegalStateException("Incompatible OnlineRecognizer constructor in Sherpa-ONNX AAR.")

                val instance = if (ctor.parameterTypes.size == 2) {
                    ctor.newInstance(null, recognizerConfig)
                } else {
                    ctor.newInstance(recognizerConfig)
                }

                val streamClass = Class.forName(CLASS_ONLINE_STREAM)
                createStreamMethod = recognizerClass.methods.firstOrNull {
                    it.name == "createStream" && it.parameterTypes.isEmpty()
                }
                isReadyMethod = recognizerClass.getMethod("isReady", streamClass)
                decodeMethod = recognizerClass.getMethod("decode", streamClass)
                getResultMethod = recognizerClass.getMethod("getResult", streamClass)
                isEndpointMethod = recognizerClass.methods.firstOrNull {
                    it.name == "isEndpoint" && it.parameterTypes.contentEquals(arrayOf(streamClass))
                }
                resetMethod = recognizerClass.methods.firstOrNull {
                    it.name == "reset" && it.parameterTypes.contentEquals(arrayOf(streamClass))
                }
                releaseRecognizerMethod = recognizerClass.methods.firstOrNull {
                    it.name == "release" && it.parameterTypes.isEmpty()
                }

                val acceptSamplesFirst = streamClass.methods.firstOrNull {
                    it.name == "acceptWaveform" &&
                        it.parameterTypes.contentEquals(arrayOf(FloatArray::class.java, Int::class.javaPrimitiveType))
                }
                val acceptRateFirst = streamClass.methods.firstOrNull {
                    it.name == "acceptWaveform" &&
                        it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, FloatArray::class.java))
                }
                if (acceptSamplesFirst != null) {
                    acceptWaveformMethod = acceptSamplesFirst
                    acceptWaveformSampleRateFirst = false
                } else if (acceptRateFirst != null) {
                    acceptWaveformMethod = acceptRateFirst
                    acceptWaveformSampleRateFirst = true
                }
                inputFinishedMethod = streamClass.methods.firstOrNull {
                    it.name == "inputFinished" && it.parameterTypes.isEmpty()
                }
                releaseStreamMethod = streamClass.methods.firstOrNull {
                    it.name == "release" && it.parameterTypes.isEmpty()
                }

                recognizer = instance
                activeConfig = config
                listener?.onStateChanged(SpeechEngineState.READY)
                Result.success(Unit)
            } catch (ex: Exception) {
                releaseInternal()
                val err = SpeechError.RecognitionFailed(
                    "Failed to initialize Sherpa-ONNX recognizer: ${ex.cause?.message ?: ex.message}"
                )
                listener?.onStateChanged(SpeechEngineState.ERROR)
                listener?.onError(err)
                Result.failure(ex)
            }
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
            activeStream = createStreamMethod?.invoke(rec)
            listener?.onStateChanged(SpeechEngineState.LISTENING)
        }
    }

    override fun acceptAudioSamples(samples: FloatArray, sampleRateHz: Int) {
        synchronized(lock) {
            val rec = recognizer ?: return
            val stream = activeStream ?: return
            try {
                if (acceptWaveformSampleRateFirst) {
                    acceptWaveformMethod?.invoke(stream, sampleRateHz, samples)
                } else {
                    acceptWaveformMethod?.invoke(stream, samples, sampleRateHz)
                }
                while (isReadyMethod?.invoke(rec, stream) == true) {
                    decodeMethod?.invoke(rec, stream)
                }
                val text = extractResultText(rec, stream)
                if (text.isNotBlank() && text != lastPartialText) {
                    lastPartialText = text
                    listener?.onPartialResult(text)
                }
            } catch (ex: Exception) {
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
                inputFinishedMethod?.invoke(stream)
                while (isReadyMethod?.invoke(rec, stream) == true) {
                    decodeMethod?.invoke(rec, stream)
                }
                val finalText = extractResultText(rec, stream).ifBlank { lastPartialText }.trim()
                releaseStreamInternal()
                lastPartialText = ""
                listener?.onStateChanged(SpeechEngineState.READY)
                listener?.onFinalResult(finalText)
            } catch (ex: Exception) {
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

    private fun extractResultText(rec: Any, stream: Any): String {
        val resultObj = getResultMethod?.invoke(rec, stream) ?: return ""
        val getText = resultObj.javaClass.methods.firstOrNull {
            it.name == "getText" && it.parameterTypes.isEmpty()
        }
        return (getText?.invoke(resultObj) as? String).orEmpty()
    }

    private fun releaseStreamInternal() {
        activeStream?.let { stream ->
            try {
                releaseStreamMethod?.invoke(stream)
            } catch (_: Exception) {
            }
        }
        activeStream = null
    }

    private fun releaseInternal() {
        releaseStreamInternal()
        recognizer?.let { rec ->
            try {
                releaseRecognizerMethod?.invoke(rec)
            } catch (_: Exception) {
            }
        }
        recognizer = null
        activeConfig = null
        lastPartialText = ""
    }

    private fun invokeSetter(target: Any, methodName: String, value: Any) {
        val method = target.javaClass.methods.firstOrNull {
            it.name == methodName && it.parameterTypes.size == 1
        } ?: return
        method.invoke(target, value)
    }

    private data class ResolvedTransducerFiles(
        val tokens: File,
        val encoder: File,
        val decoder: File,
        val joiner: File
    )

    private fun resolveTransducerFiles(dir: File): ResolvedTransducerFiles? {
        val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        val tokens = files.firstOrNull { it.name.equals("tokens.txt", ignoreCase = true) } ?: return null
        val encoder = files.firstOrNull {
            it.name.startsWith("encoder", ignoreCase = true) && it.name.endsWith(".onnx", ignoreCase = true)
        } ?: return null
        val decoder = files.firstOrNull {
            it.name.startsWith("decoder", ignoreCase = true) && it.name.endsWith(".onnx", ignoreCase = true)
        } ?: return null
        val joiner = files.firstOrNull {
            it.name.startsWith("joiner", ignoreCase = true) && it.name.endsWith(".onnx", ignoreCase = true)
        } ?: return null
        return ResolvedTransducerFiles(tokens, encoder, decoder, joiner)
    }

    companion object {
        private const val CLASS_ONLINE_RECOGNIZER = "com.k2fsa.sherpa.onnx.OnlineRecognizer"
        private const val CLASS_ONLINE_RECOGNIZER_CONFIG = "com.k2fsa.sherpa.onnx.OnlineRecognizerConfig"
        private const val CLASS_ONLINE_MODEL_CONFIG = "com.k2fsa.sherpa.onnx.OnlineModelConfig"
        private const val CLASS_ONLINE_TRANSDUCER_CONFIG = "com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig"
        private const val CLASS_FEATURE_CONFIG = "com.k2fsa.sherpa.onnx.FeatureConfig"
        private const val CLASS_ONLINE_STREAM = "com.k2fsa.sherpa.onnx.OnlineStream"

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
                Class.forName(CLASS_ONLINE_RECOGNIZER)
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
            "Awaiting sherpa-onnx-*.aar in speech/libs/"
        }
    }

    override fun create(): SpeechEngine = SherpaOnnxSpeechEngine()
}
