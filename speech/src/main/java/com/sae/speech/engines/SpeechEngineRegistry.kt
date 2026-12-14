package com.sae.speech.engines

import android.content.Context
import com.sae.speech.android.AndroidBuiltInSpeechEngineFactory
import com.sae.speech.api.SpeechEngineFactory
import com.sae.speech.sherpa.SherpaOnnxEngineFactory

/**
 * Registry of modular SpeechEngineFactory adapters.
 * Defaults to Android Built-in STT so Hold-to-Talk works immediately without external AARs,
 * while keeping Sherpa-ONNX Streaming Zipformer selectable when bundled and loaded.
 */
class SpeechEngineRegistry(
    context: Context,
    initialFactories: List<SpeechEngineFactory> = listOf(
        AndroidBuiltInSpeechEngineFactory(context),
        SherpaOnnxEngineFactory()
    )
) {
    private val factories = LinkedHashMap<String, SpeechEngineFactory>()

    init {
        initialFactories.forEach { register(it) }
    }

    fun register(factory: SpeechEngineFactory) {
        factories[factory.engineId] = factory
    }

    fun getAll(): List<SpeechEngineFactory> = factories.values.toList()

    fun getById(engineId: String): SpeechEngineFactory? = factories[engineId]

    fun defaultFactory(): SpeechEngineFactory = factories.values.first()
}
