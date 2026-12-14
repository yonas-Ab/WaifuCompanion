package com.sae.speech.controller

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.sae.speech.api.SpeechConfig
import com.sae.speech.api.SpeechEngine
import com.sae.speech.api.SpeechEngineFactory
import com.sae.speech.api.SpeechEngineState
import com.sae.speech.api.SpeechError
import com.sae.speech.api.SpeechListener
import com.sae.speech.audio.AudioCaptureManager
import com.sae.speech.engines.SpeechEngineRegistry
import com.sae.speech.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

sealed class SpeechSessionState {
    data object Idle : SpeechSessionState()
    data object Initializing : SpeechSessionState()
    data class PausedForAudio(val turnId: String) : SpeechSessionState()
    data class Recording(val turnId: String, val partialText: String) : SpeechSessionState()
    data class Finalizing(val turnId: String, val partialText: String) : SpeechSessionState()
    data class Error(val message: String, val recoverable: Boolean = true) : SpeechSessionState()
}

/**
 * Owns the native speech recording and inference lifecycle.
 * - Streams partial results strictly for local/WebView preview (`onPartialPreview`).
 * - Emits finalized utterance chunks immediately from `onFinalResult` (`onChunkFinalized`).
 * - Supports fast chunked continuation while held and echo-aware pausing during speaker audio.
 */
class SpeechController(
    private val context: Context,
    val registry: SpeechEngineRegistry = SpeechEngineRegistry(context),
    val modelManager: ModelManager = ModelManager(context)
) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    private val audioCapture = AudioCaptureManager(sampleRateHz = 16000)

    private val _sessionState = MutableStateFlow<SpeechSessionState>(SpeechSessionState.Idle)
    val sessionState: StateFlow<SpeechSessionState> = _sessionState.asStateFlow()

    private val _selectedEngineId = MutableStateFlow(registry.defaultFactory().engineId)
    val selectedEngineId: StateFlow<String> = _selectedEngineId.asStateFlow()

    @Volatile
    var pauseDuringAudioPlayback: Boolean = true

    private var activeEngine: SpeechEngine? = null
    private var activeEngineId: String? = null
    private var activeFactory: SpeechEngineFactory? = null
    private var initializedModelPath: String? = null

    private var currentHoldId: String? = null
    private var isHolding: Boolean = false
    private var emittedChunkCount: Int = 0
    private var cancelledHoldId: String? = null
    private var waitForAudioJob: Job? = null

    private var partialPreviewCallback: ((String) -> Unit)? = null
    private var chunkFinalizedCallback: ((turnId: String, finalText: String) -> Unit)? = null

    fun selectEngine(engineId: String) {
        if (_selectedEngineId.value == engineId) return
        if (isSpeechActive()) return
        releaseEngine()
        _selectedEngineId.value = engineId
    }

    fun hasRecordAudioPermission(): Boolean = audioCapture.hasRecordPermission(context)

    fun isSpeechActive(): Boolean {
        return _sessionState.value is SpeechSessionState.Initializing ||
            _sessionState.value is SpeechSessionState.PausedForAudio ||
            _sessionState.value is SpeechSessionState.Recording ||
            _sessionState.value is SpeechSessionState.Finalizing
    }

    fun beginHoldToTalk(
        onPartialPreview: (String) -> Unit = {},
        onChunkFinalized: (turnId: String, finalText: String) -> Unit = { _, _ -> }
    ) {
        if (isSpeechActive()) return

        if (!audioCapture.hasRecordPermission(context)) {
            _sessionState.value = SpeechSessionState.Error(
                "Microphone permission is required for hold-to-talk."
            )
            return
        }

        val factory = registry.getById(_selectedEngineId.value) ?: registry.defaultFactory()
        if (!factory.isRuntimeAvailable()) {
            _sessionState.value = SpeechSessionState.Error(factory.runtimeStatusSummary())
            return
        }

        val requiresModel = factory.capabilities.requiresLocalModel
        val activeModel = if (requiresModel) modelManager.getActiveModel(factory.engineId) else null
        if (requiresModel && activeModel == null) {
            _sessionState.value = SpeechSessionState.Error(
                "No active STT model installed. Open Settings -> Speech & Models to import or download a model."
            )
            return
        }

        val holdId = UUID.randomUUID().toString()
        currentHoldId = holdId
        cancelledHoldId = null
        isHolding = true
        emittedChunkCount = 0
        partialPreviewCallback = onPartialPreview
        chunkFinalizedCallback = onChunkFinalized
        waitForAudioJob?.cancel()

        scope.launch {
            _sessionState.value = SpeechSessionState.Initializing

            if (activeEngine == null || activeEngineId != factory.engineId) {
                releaseEngineInternal()
                val created = factory.create()
                created.setListener(engineListener)
                activeEngine = created
                activeEngineId = factory.engineId
                activeFactory = factory
                initializedModelPath = null
            }

            val engine = activeEngine ?: return@launch
            val targetModelPath = activeModel?.directoryPath ?: "__builtin__"
            if (initializedModelPath != targetModelPath) {
                val initResult = engine.initialize(
                    SpeechConfig(
                        modelDirectoryPath = activeModel?.directoryPath.orEmpty(),
                        sampleRateHz = factory.capabilities.sampleRateHz,
                        numThreads = 2
                    )
                )
                if (initResult.isFailure) {
                    if (cancelledHoldId == holdId || !isHolding) {
                        _sessionState.value = SpeechSessionState.Idle
                    }
                    return@launch
                }
                initializedModelPath = targetModelPath
            }

            if (cancelledHoldId == holdId || !isHolding) {
                currentHoldId = null
                _sessionState.value = SpeechSessionState.Idle
                return@launch
            }

            startChunkListening(holdId, engine, factory)
        }
    }

    fun finishHoldToTalk(
        onFinalized: ((turnId: String, finalText: String) -> Unit)? = null
    ) {
        if (onFinalized != null) {
            chunkFinalizedCallback = onFinalized
        }
        val holdId = currentHoldId ?: return
        if (cancelledHoldId == holdId) return

        isHolding = false
        waitForAudioJob?.cancel()

        when (val state = _sessionState.value) {
            is SpeechSessionState.Initializing -> {
                currentHoldId = null
                partialPreviewCallback?.invoke("")
                _sessionState.value = SpeechSessionState.Idle
            }
            is SpeechSessionState.PausedForAudio -> {
                if (activeFactory?.capabilities?.usesExternalAudioCapture == true) {
                    _sessionState.value = SpeechSessionState.Finalizing(
                        turnId = holdId,
                        partialText = ""
                    )
                    audioCapture.stop()
                    activeEngine?.stopListening()
                } else {
                    currentHoldId = null
                    partialPreviewCallback?.invoke("")
                    _sessionState.value = SpeechSessionState.Idle
                }
            }
            is SpeechSessionState.Recording -> {
                _sessionState.value = SpeechSessionState.Finalizing(
                    turnId = holdId,
                    partialText = state.partialText
                )
                audioCapture.stop()
                activeEngine?.stopListening()
            }
            else -> Unit
        }
    }

    fun cancelHoldToTalk() {
        val holdId = currentHoldId
        cancelledHoldId = holdId
        currentHoldId = null
        isHolding = false
        waitForAudioJob?.cancel()
        audioCapture.stop()
        activeEngine?.cancelListening()
        partialPreviewCallback?.invoke("")
        partialPreviewCallback = null
        chunkFinalizedCallback = null
        _sessionState.value = SpeechSessionState.Idle
    }

    fun clearError() {
        if (_sessionState.value is SpeechSessionState.Error) {
            _sessionState.value = SpeechSessionState.Idle
        }
    }

    fun releaseEngine() {
        isHolding = false
        waitForAudioJob?.cancel()
        audioCapture.stop()
        releaseEngineInternal()
        currentHoldId = null
        partialPreviewCallback = null
        chunkFinalizedCallback = null
        _sessionState.value = SpeechSessionState.Idle
    }

    private fun startChunkListening(
        holdId: String,
        engine: SpeechEngine,
        factory: SpeechEngineFactory
    ) {
        if (cancelledHoldId == holdId || !isHolding || currentHoldId != holdId) return

        if (isSpeakerAudioPlaying()) {
            _sessionState.value = SpeechSessionState.PausedForAudio(holdId)
            waitForAudioJob?.cancel()
            waitForAudioJob = scope.launch {
                while (isHolding && currentHoldId == holdId && cancelledHoldId != holdId && isSpeakerAudioPlaying()) {
                    delay(200L)
                }
                if (isHolding && currentHoldId == holdId && cancelledHoldId != holdId) {
                    launchListeningNow(holdId, engine, factory)
                }
            }
            return
        }

        launchListeningNow(holdId, engine, factory)
    }

    private fun launchListeningNow(
        holdId: String,
        engine: SpeechEngine,
        factory: SpeechEngineFactory
    ) {
        if (cancelledHoldId == holdId || !isHolding || currentHoldId != holdId) return
        engine.startListening()
        if (factory.capabilities.usesExternalAudioCapture) {
            val started = audioCapture.start(
                context = context,
                scope = scope,
                onSamples = { samples, sampleRate ->
                    if (!isHolding || currentHoldId != holdId || cancelledHoldId == holdId) return@start
                    if (isSpeakerAudioPlaying()) {
                        if (_sessionState.value !is SpeechSessionState.PausedForAudio) {
                            _sessionState.value = SpeechSessionState.PausedForAudio(holdId)
                        }
                    } else {
                        if (_sessionState.value is SpeechSessionState.PausedForAudio) {
                            _sessionState.value = SpeechSessionState.Recording(turnId = holdId, partialText = "")
                        }
                        engine.acceptAudioSamples(samples, sampleRate)
                    }
                },
                onError = { err ->
                    audioCapture.stop()
                    engine.cancelListening()
                    if (currentHoldId == holdId) {
                        isHolding = false
                        currentHoldId = null
                        _sessionState.value = SpeechSessionState.Error(err.message, err.recoverable)
                    }
                }
            )
            if (started) {
                _sessionState.value = SpeechSessionState.Recording(turnId = holdId, partialText = "")
            } else {
                engine.cancelListening()
                isHolding = false
                currentHoldId = null
            }
        } else {
            _sessionState.value = SpeechSessionState.Recording(turnId = holdId, partialText = "")
        }
    }

    private fun isHeadsetConnected(): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.any { device ->
            device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }
    }

    private fun isSpeakerAudioPlaying(): Boolean {
        if (!pauseDuringAudioPlayback) return false
        if (isHeadsetConnected()) return false
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        return audioManager.isMusicActive
    }

    private fun releaseEngineInternal() {
        activeEngine?.setListener(null)
        activeEngine?.release()
        activeEngine = null
        activeEngineId = null
        activeFactory = null
        initializedModelPath = null
    }

    private val engineListener = object : SpeechListener {
        override fun onStateChanged(state: SpeechEngineState) = Unit

        override fun onPartialResult(text: String) {
            val current = _sessionState.value
            if (current is SpeechSessionState.Recording) {
                _sessionState.value = current.copy(partialText = text)
                partialPreviewCallback?.invoke(text)
            }
        }

        override fun onFinalResult(text: String) {
            val holdId = currentHoldId
            if (holdId == null || cancelledHoldId == holdId) {
                partialPreviewCallback?.invoke("")
                _sessionState.value = SpeechSessionState.Idle
                return
            }

            val cleaned = text.trim()
            if (cleaned.isNotEmpty()) {
                emittedChunkCount++
                val chunkId = "$holdId-$emittedChunkCount"
                chunkFinalizedCallback?.invoke(chunkId, cleaned)
            }

            // Clear live preview once the finalized chunk is submitted
            partialPreviewCallback?.invoke("")

            val engine = activeEngine
            val factory = activeFactory
            if (isHolding && engine != null && factory != null) {
                if (factory.capabilities.usesExternalAudioCapture) {
                    _sessionState.value = SpeechSessionState.Recording(turnId = holdId, partialText = "")
                } else {
                    audioCapture.stop()
                    startChunkListening(holdId, engine, factory)
                }
                return
            }

            currentHoldId = null
            if (cleaned.isEmpty() && emittedChunkCount == 0) {
                _sessionState.value = SpeechSessionState.Error(
                    "No recognizable speech detected. Hold and speak clearly."
                )
            } else {
                _sessionState.value = SpeechSessionState.Idle
            }
        }

        override fun onError(error: SpeechError) {
            audioCapture.stop()
            val holdId = currentHoldId
            val isSilentNoMatch = error.message.contains("No speech detected", ignoreCase = true)

            if (holdId != null && cancelledHoldId != holdId && isHolding && isSilentNoMatch) {
                val engine = activeEngine
                val factory = activeFactory
                if (engine != null && factory != null) {
                    partialPreviewCallback?.invoke("")
                    startChunkListening(holdId, engine, factory)
                    return
                }
            }

            partialPreviewCallback?.invoke("")
            isHolding = false
            currentHoldId = null

            if (emittedChunkCount > 0 && isSilentNoMatch) {
                _sessionState.value = SpeechSessionState.Idle
            } else {
                _sessionState.value = SpeechSessionState.Error(error.message, error.recoverable)
            }
        }
    }
}
