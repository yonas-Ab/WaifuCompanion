package com.sae.speech.engines

import com.sae.speech.api.SpeechEngineFactory
import com.sae.speech.sherpa.SherpaOnnxEngineFactory

/**
 * Registry of modular SpeechEngineFactory adapters.
 * Future ONNX engines, native Android adapters, or remote STT providers can be registered here
 * without rewriting the UI or recording controller.
 */
class SpeechEngineRegistry(
    initialFactories: List<SpeechEngineFactory> = listOf(SherpaOnnxEngineFactory())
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
