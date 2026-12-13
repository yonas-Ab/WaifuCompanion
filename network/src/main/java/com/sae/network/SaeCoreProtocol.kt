package com.sae.network

/**
 * Configurable endpoint settings for SaeCore.
 * Default host is 127.0.0.1 and default port is 9696, but both are user-configurable.
 */
data class SaeCoreConfig(
    val host: String = DEFAULT_HOST,
    val port: Int = DEFAULT_PORT,
    val useTls: Boolean = false,
    val wsPath: String = DEFAULT_WS_PATH
) {
    fun buildWebSocketUrl(): String {
        val scheme = if (useTls) "wss" else "ws"
        val normalizedPath = if (wsPath.startsWith("/")) wsPath else "/$wsPath"
        return "$scheme://${host.trim()}:$port$normalizedPath"
    }

    fun buildHttpBaseUrl(): String {
        val scheme = if (useTls) "https" else "http"
        return "$scheme://${host.trim()}:$port"
    }

    companion object {
        const val DEFAULT_HOST = "127.0.0.1"
        const val DEFAULT_PORT = 9696
        const val DEFAULT_WS_PATH = "/ws/session"
    }
}

sealed class SaeCoreConnectionState {
    data object Disconnected : SaeCoreConnectionState()
    data object Connecting : SaeCoreConnectionState()
    data class Connected(val sessionId: String, val endpointUrl: String) : SaeCoreConnectionState()
    data class Reconnecting(val attempt: Int, val reason: String) : SaeCoreConnectionState()
    data class Error(val message: String) : SaeCoreConnectionState()
}

data class SaeCoreHealthResult(
    val isReachable: Boolean,
    val statusDetail: String,
    val latencyMs: Long
)

data class PendingTranscript(
    val messageId: String,
    val text: String,
    val createdAtMs: Long = System.currentTimeMillis(),
    val failureReason: String? = null
)

data class AssistantTurnState(
    val messageId: String? = null,
    val userText: String = "",
    val assistantText: String = "",
    val isStreaming: Boolean = false,
    val isComplete: Boolean = false,
    val errorMessage: String? = null,
    val updatedAtMs: Long = 0L
)

/**
 * Expected SaeCore WebSocket JSON contract on `ws://HOST:9696/ws/session`.
 *
 * Client -> SaeCore:
 * - User message:
 *   `{"type":"user_message","session_id":"<uuid>","message_id":"<uuid>","text":"...","timestamp":1730000000000}`
 * - Cancel active turn:
 *   `{"type":"cancel","session_id":"<uuid>","message_id":"<uuid>"}`
 *
 * SaeCore -> Client:
 * - Session ack:
 *   `{"type":"session_ack","session_id":"<uuid>"}`
 * - Streaming token/chunk:
 *   `{"type":"assistant_delta","message_id":"<uuid>","delta":"..."}`
 * - Final response:
 *   `{"type":"assistant_final","message_id":"<uuid>","text":"..."}`
 * - Error:
 *   `{"type":"error","message_id":"<uuid>","error":"..."}`
 */
object SaeCoreProtocol
