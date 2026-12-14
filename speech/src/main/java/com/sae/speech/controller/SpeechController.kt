package com.sae.speech.controller

import android.content.Context
import com.sae.speech.api.SpeechConfig
import com.sae.speech.api.SpeechEngine
import com.sae.speech.api.SpeechEngineState
import com.sae.speech.api.SpeechError
import com.sae.speech.api.SpeechListener
import com.sae.speech.audio.AudioCaptureManager
import com.sae.speech.engines.SpeechEngineRegistry
import com.sae.speech.models.ModelManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.UUID

sealed class SpeechSessionState {
    data object Idle : SpeechSessionState()
    data object Initializing : SpeechSessionState()
    data class Recording(val turnId: String, val partialText: String) : SpeechSessionState()
    data class Finalizing(val turnId: String, val partialText: String) : SpeechSessionState()
    data class Error(val message: String, val recoverable: Boolean = true) : SpeechSessionState()
}

/**
 * Owns the native speech recording and inference lifecycle.
 * - Guarantees only one SpeechEngine instance is active at any time (memory optimization).
 * - Initializes the STT engine lazily when needed.
 * - Keeps partial transcripts strictly local to Android.
 * - Prevents duplicate submissions via per-turn IDs and single-shot finalization.
 * - Supports cancellation without emitting a finalized transcript.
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

    private var activeEngine: SpeechEngine? = null
    private var activeEngineId: String? = null
    private var initializedModelPath: String? = null
    private var currentTurnId: String? = null
    private var pendingFinalizeCallback: ((turnId: String, finalText: String) -> Unit)? = null
    private var earlyFinalResult: Pair<String, String>? = null
    private var cancelledTurnId: String? = null
    private val emittedTurnIds = HashSet<String>()

    fun selectEngine(engineId: String) {
        if (_selectedEngineId.value == engineId) return
        if (_sessionState.value is SpeechSessionState.Recording ||
            _sessionState.value is SpeechSessionState.Finalizing
        ) {
            return
        }
        releaseEngine()
        _selectedEngineId.value = engineId
    }

    fun hasRecordAudioPermission(): Boolean = audioCapture.hasRecordPermission(context)

    fun isSpeechActive(): Boolean {
        return _sessionState.value is SpeechSessionState.Initializing ||
            _sessionState.value is SpeechSessionState.Recording ||
            _sessionState.value is SpeechSessionState.Finalizing
    }

    fun beginHoldToTalk() {
        if (isSpeechActive()) return

        if (!audioCapture.hasRecordPermission(context)) {
            _sessionState.value = SpeechSessionState.Error(
                "Microphone permission is required for hold-to-talk."
            )
            return
        }

        val factory = registry.getById(_selectedEngineId.value) ?: registry.defaultFactory()
        if (!factory.isRuntimeAvailable()) {
            _sessionState.value = SpeechSessionState.Error(
                factory.runtimeStatusSummary()
            )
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

        val turnId = UUID.randomUUID().toString()
        currentTurnId = turnId
        cancelledTurnId = null
        pendingFinalizeCallback = null
        earlyFinalResult = null

        scope.launch {
            _sessionState.value = SpeechSessionState.Initializing

            if (activeEngine == null || activeEngineId != factory.engineId) {
                releaseEngineInternal()
                val created = factory.create()
                created.setListener(engineListener)
                activeEngine = created
                activeEngineId = factory.engineId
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
                    if (cancelledTurnId == turnId) {
                        _sessionState.value = SpeechSessionState.Idle
                    }
                    return@launch
                }
                initializedModelPath = targetModelPath
            }

            // User may have already released or cancelled while initializing
            if (cancelledTurnId == turnId) {
                currentTurnId = null
                _sessionState.value = SpeechSessionState.Idle
                return@launch
            }

            engine.startListening()
            if (factory.capabilities.usesExternalAudioCapture) {
                val started = audioCapture.start(
                    context = context,
                    scope = scope,
                    onSamples = { samples, sampleRate ->
                        engine.acceptAudioSamples(samples, sampleRate)
                    },
                    onError = { err ->
                        audioCapture.stop()
                        engine.cancelListening()
                        if (currentTurnId == turnId) {
                            currentTurnId = null
                            _sessionState.value = SpeechSessionState.Error(err.message, err.recoverable)
                        }
                    }
                )
                if (started) {
                    _sessionState.value = SpeechSessionState.Recording(turnId = turnId, partialText = "")
                } else {
                    engine.cancelListening()
                    currentTurnId = null
                }
            } else {
                _sessionState.value = SpeechSessionState.Recording(turnId = turnId, partialText = "")
            }
        }
    }

    fun finishHoldToTalk(onFinalized: (turnId: String, finalText: String) -> Unit) {
        val turnId = currentTurnId ?: return
        if (cancelledTurnId == turnId) return

        val state = _sessionState.value
        if (state is SpeechSessionState.Initializing) {
            // Released before recording actually began -> cancel cleanly
            cancelHoldToTalk()
            return
        }
        if (state !is SpeechSessionState.Recording) {
            return
        }

        // If the engine already produced onResults() before finger release, emit immediately.
        val buffered = earlyFinalResult
        if (buffered != null && buffered.first == turnId) {
            earlyFinalResult = null
            currentTurnId = null
            pendingFinalizeCallback = null
            audioCapture.stop()
            _sessionState.value = SpeechSessionState.Idle
            if (emittedTurnIds.add(turnId) && buffered.second.isNotBlank()) {
                onFinalized(turnId, buffered.second)
            }
            return
        }

        pendingFinalizeCallback = onFinalized
        _sessionState.value = SpeechSessionState.Finalizing(
            turnId = turnId,
            partialText = state.partialText
        )
        audioCapture.stop()
        activeEngine?.stopListening()
    }

    fun cancelHoldToTalk() {
        val turnId = currentTurnId
        cancelledTurnId = turnId
        currentTurnId = null
        pendingFinalizeCallback = null
        earlyFinalResult = null
        audioCapture.stop()
        activeEngine?.cancelListening()
        _sessionState.value = SpeechSessionState.Idle
    }

    fun clearError() {
        if (_sessionState.value is SpeechSessionState.Error) {
            _sessionState.value = SpeechSessionState.Idle
        }
    }

    fun releaseEngine() {
        audioCapture.stop()
        releaseEngineInternal()
        currentTurnId = null
        pendingFinalizeCallback = null
        earlyFinalResult = null
        _sessionState.value = SpeechSessionState.Idle
    }

    private fun releaseEngineInternal() {
        activeEngine?.setListener(null)
        activeEngine?.release()
        activeEngine = null
        activeEngineId = null
        initializedModelPath = null
    }

    private val engineListener = object : SpeechListener {
        override fun onStateChanged(state: SpeechEngineState) {
            // Managed directly via SpeechSessionState
        }

        override fun onPartialResult(text: String) {
            val current = _sessionState.value
            if (current is SpeechSessionState.Recording) {
                _sessionState.value = current.copy(partialText = text)
            }
        }

        override fun onFinalResult(text: String) {
            val turnId = currentTurnId
            val callback = pendingFinalizeCallback

            if (turnId == null || cancelledTurnId == turnId) {
                currentTurnId = null
                pendingFinalizeCallback = null
                earlyFinalResult = null
                _sessionState.value = SpeechSessionState.Idle
                return
            }

            val cleaned = text.trim()

            // If finger is still held down (Recording state, no callback yet), keep locally until release
            if (callback == null && _sessionState.value is SpeechSessionState.Recording) {
                if (cleaned.isEmpty()) {
                    currentTurnId = null
                    earlyFinalResult = null
                    _sessionState.value = SpeechSessionState.Error(
                        "No recognizable speech detected. Hold and speak clearly."
                    )
                } else {
                    earlyFinalResult = turnId to cleaned
                    _sessionState.value = SpeechSessionState.Recording(
                        turnId = turnId,
                        partialText = cleaned
                    )
                }
                return
            }

            currentTurnId = null
            pendingFinalizeCallback = null
            earlyFinalResult = null

            if (!emittedTurnIds.add(turnId)) {
                _sessionState.value = SpeechSessionState.Idle
                return
            }

            if (cleaned.isEmpty()) {
                _sessionState.value = SpeechSessionState.Error(
                    "No recognizable speech detected. Hold and speak clearly."
                )
                return
            }

            _sessionState.value = SpeechSessionState.Idle
            callback?.invoke(turnId, cleaned)
        }

        override fun onError(error: SpeechError) {
            audioCapture.stop()
            currentTurnId = null
            pendingFinalizeCallback = null
            earlyFinalResult = null
            _sessionState.value = SpeechSessionState.Error(error.message, error.recoverable)
        }
    }
}
