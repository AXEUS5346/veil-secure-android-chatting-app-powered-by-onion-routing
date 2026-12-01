package app.veil.engine

import app.veil.protocol.Envelope

interface FeatureHandler {
    val types: Set<String>
    suspend fun handle(envelope: Envelope)
}

class FeatureRegistry {
    private val handlers = linkedMapOf<String, FeatureHandler>()

    fun register(handler: FeatureHandler) {
        handler.types.forEach { type ->
            check(type !in handlers) { "Duplicate handler for $type" }
            handlers[type] = handler
        }
    }

    fun handler(type: String): FeatureHandler? = handlers[type]
    fun supportedTypes(): Set<String> = handlers.keys.toSet()
}
