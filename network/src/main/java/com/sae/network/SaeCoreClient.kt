package com.sae.network

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Dedicated SaeCore HTTP + WebSocket client independent of WebView and speech engines.
 * Maintains session/message IDs, prevents duplicate submissions, retains unsent finalized
 * transcripts across disconnects, and supports cancellation and exponential-backoff reconnects.
 */
class SaeCoreClient {

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val _connectionState = MutableStateFlow<SaeCoreConnectionState>(SaeCoreConnectionState.Disconnected)
    val connectionState: StateFlow<SaeCoreConnectionState> = _connectionState.asStateFlow()

    private val _assistantTurn = MutableStateFlow(AssistantTurnState())
    val assistantTurn: StateFlow<AssistantTurnState> = _assistantTurn.asStateFlow()

    private val _pendingTranscript = MutableStateFlow<PendingTranscript?>(null)
    val pendingTranscript: StateFlow<PendingTranscript?> = _pendingTranscript.asStateFlow()

    private val _completedResponses = MutableSharedFlow<AssistantTurnState>(extraBufferCapacity = 8)
    val completedResponses: SharedFlow<AssistantTurnState> = _completedResponses.asSharedFlow()

    private var activeConfig: SaeCoreConfig = SaeCoreConfig()
    private var activeSocket: WebSocket? = null
    private var sessionId: String = UUID.randomUUID().toString()
    private var shouldStayConnected: Boolean = false
    private var reconnectJob: Job? = null
    private var reconnectAttempt: Int = 0
    private val submittedMessageIds = HashSet<String>()

    fun connect(config: SaeCoreConfig) {
        if (config.host.isBlank() || config.port !in 1..65535) {
            _connectionState.value = SaeCoreConnectionState.Error("Invalid SaeCore host or port.")
            return
        }
        val configChanged = activeConfig != config
        activeConfig = config
        shouldStayConnected = true

        if (!configChanged &&
            (_connectionState.value is SaeCoreConnectionState.Connected ||
                _connectionState.value is SaeCoreConnectionState.Connecting)
        ) {
            return
        }

        reconnectJob?.cancel()
        reconnectAttempt = 0
        openSocket()
    }

    fun disconnect() {
        shouldStayConnected = false
        reconnectJob?.cancel()
        reconnectJob = null
        activeSocket?.close(1000, "Client closed session")
        activeSocket = null
        _connectionState.value = SaeCoreConnectionState.Disconnected
    }

    /**
     * Sends a single finalized transcript to SaeCore.
     * Prevents duplicate submissions for the same `messageId` and preserves the transcript
     * in `pendingTranscript` if the WebSocket is disconnected or fails to send.
     */
    fun sendFinalizedTranscript(messageId: String, text: String, config: SaeCoreConfig = activeConfig) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return

        synchronized(submittedMessageIds) {
            if (!submittedMessageIds.add(messageId)) {
                return
            }
        }

        activeConfig = config
        _assistantTurn.value = AssistantTurnState(
            messageId = messageId,
            userText = trimmed,
            assistantText = "",
            isStreaming = true,
            isComplete = false,
            updatedAtMs = System.currentTimeMillis()
        )

        val payload = JSONObject().apply {
            put("type", "user_message")
            put("session_id", sessionId)
            put("message_id", messageId)
            put("text", trimmed)
            put("timestamp", System.currentTimeMillis())
        }.toString()

        val socket = activeSocket
        val isConnected = _connectionState.value is SaeCoreConnectionState.Connected
        if (socket != null && isConnected && socket.send(payload)) {
            _pendingTranscript.value = null
        } else {
            // Preserve transcript locally so network failure never loses user speech
            _pendingTranscript.value = PendingTranscript(
                messageId = messageId,
                text = trimmed,
                failureReason = "SaeCore WebSocket not connected (${config.buildWebSocketUrl()})."
            )
            _assistantTurn.value = _assistantTurn.value.copy(
                isStreaming = false,
                errorMessage = "Queued locally: SaeCore is disconnected."
            )
            if (!shouldStayConnected || activeSocket == null) {
                connect(config)
            }
        }
    }

    fun retryPendingTranscript() {
        val pending = _pendingTranscript.value ?: return
        val socket = activeSocket
        val isConnected = _connectionState.value is SaeCoreConnectionState.Connected
        if (socket != null && isConnected) {
            val payload = JSONObject().apply {
                put("type", "user_message")
                put("session_id", sessionId)
                put("message_id", pending.messageId)
                put("text", pending.text)
                put("timestamp", System.currentTimeMillis())
            }.toString()
            if (socket.send(payload)) {
                _pendingTranscript.value = null
                _assistantTurn.value = AssistantTurnState(
                    messageId = pending.messageId,
                    userText = pending.text,
                    isStreaming = true,
                    isComplete = false,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
        } else {
            connect(activeConfig)
        }
    }

    fun discardPendingTranscript() {
        _pendingTranscript.value = null
        _assistantTurn.value = AssistantTurnState()
    }

    fun cancelActiveTurn() {
        val current = _assistantTurn.value
        val msgId = current.messageId ?: return
        val payload = JSONObject().apply {
            put("type", "cancel")
            put("session_id", sessionId)
            put("message_id", msgId)
        }.toString()
        activeSocket?.send(payload)
        _assistantTurn.value = current.copy(isStreaming = false, isComplete = true)
    }

    suspend fun checkHealth(config: SaeCoreConfig): SaeCoreHealthResult = withContext(Dispatchers.IO) {
        isEndpointReachable(config.host, config.port, healthPath = "/health")
    }

    private fun openSocket() {
        activeSocket?.cancel()
        activeSocket = null

        val url = activeConfig.buildWebSocketUrl()
        _connectionState.value = SaeCoreConnectionState.Connecting

        val request = try {
            Request.Builder().url(url).build()
        } catch (ex: Exception) {
            _connectionState.value = SaeCoreConnectionState.Error(ex.localizedMessage ?: "Invalid WebSocket URL")
            return
        }

        activeSocket = httpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                reconnectAttempt = 0
                _connectionState.value = SaeCoreConnectionState.Connected(sessionId, url)

                // Automatically flush queued finalized transcript if user spoke while offline
                _pendingTranscript.value?.let {
                    retryPendingTranscript()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleIncomingMessage(text)
            }

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                activeSocket = null
                if (shouldStayConnected) {
                    scheduleReconnect(reason.ifBlank { "Closed ($code)" })
                } else {
                    _connectionState.value = SaeCoreConnectionState.Disconnected
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                activeSocket = null
                val reason = t.localizedMessage ?: "Connection failed"
                if (_assistantTurn.value.isStreaming && _assistantTurn.value.assistantText.isEmpty()) {
                    val turn = _assistantTurn.value
                    if (!turn.messageId.isNullOrBlank() && turn.userText.isNotBlank() && _pendingTranscript.value == null) {
                        _pendingTranscript.value = PendingTranscript(
                            messageId = turn.messageId,
                            text = turn.userText,
                            failureReason = reason
                        )
                    }
                    _assistantTurn.value = turn.copy(isStreaming = false, errorMessage = reason)
                }

                if (shouldStayConnected) {
                    scheduleReconnect(reason)
                } else {
                    _connectionState.value = SaeCoreConnectionState.Error(reason)
                }
            }
        })
    }

    private fun handleIncomingMessage(raw: String) {
        try {
            val json = JSONObject(raw)
            val type = json.optString("type", "")
            val msgId = json.optString("message_id", _assistantTurn.value.messageId.orEmpty())

            when (type) {
                "session_ack" -> {
                    val ackSession = json.optString("session_id", "").ifBlank { sessionId }
                    sessionId = ackSession
                    _connectionState.value = SaeCoreConnectionState.Connected(
                        sessionId,
                        activeConfig.buildWebSocketUrl()
                    )
                }
                "assistant_delta", "assistant_chunk", "delta" -> {
                    val delta = json.optString("delta", json.optString("text", ""))
                    val current = _assistantTurn.value
                    _assistantTurn.value = current.copy(
                        messageId = msgId.ifBlank { current.messageId },
                        assistantText = current.assistantText + delta,
                        isStreaming = true,
                        isComplete = false,
                        errorMessage = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
                "assistant_final", "assistant_message", "response" -> {
                    val fullText = json.optString("text", json.optString("content", _assistantTurn.value.assistantText))
                    val completed = _assistantTurn.value.copy(
                        messageId = msgId.ifBlank { _assistantTurn.value.messageId },
                        assistantText = fullText,
                        isStreaming = false,
                        isComplete = true,
                        errorMessage = null,
                        updatedAtMs = System.currentTimeMillis()
                    )
                    _assistantTurn.value = completed
                    _completedResponses.tryEmit(completed)
                }
                "error" -> {
                    val err = json.optString("error", json.optString("message", "SaeCore error"))
                    _assistantTurn.value = _assistantTurn.value.copy(
                        isStreaming = false,
                        isComplete = false,
                        errorMessage = err,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
                else -> {
                    // Fallback if backend returns plain JSON with text/response field without type
                    val fallbackText = json.optString("text", json.optString("response", ""))
                    if (fallbackText.isNotBlank()) {
                        val completed = _assistantTurn.value.copy(
                            messageId = msgId.ifBlank { _assistantTurn.value.messageId },
                            assistantText = fallbackText,
                            isStreaming = false,
                            isComplete = true,
                            errorMessage = null,
                            updatedAtMs = System.currentTimeMillis()
                        )
                        _assistantTurn.value = completed
                        _completedResponses.tryEmit(completed)
                    }
                }
            }
        } catch (_: Exception) {
            // Non-JSON text frame fallback
            if (raw.isNotBlank()) {
                val completed = _assistantTurn.value.copy(
                    assistantText = raw,
                    isStreaming = false,
                    isComplete = true,
                    errorMessage = null,
                    updatedAtMs = System.currentTimeMillis()
                )
                _assistantTurn.value = completed
                _completedResponses.tryEmit(completed)
            }
        }
    }

    private fun scheduleReconnect(reason: String) {
        if (reconnectJob?.isActive == true) return
        reconnectAttempt++
        val delayMs = (1000L * (1 shl (reconnectAttempt - 1).coerceAtMost(4))).coerceAtMost(15000L)
        _connectionState.value = SaeCoreConnectionState.Reconnecting(reconnectAttempt, reason)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (shouldStayConnected) {
                openSocket()
            }
        }
    }

    fun release() {
        disconnect()
        httpClient.dispatcher.executorService.shutdown()
    }

    companion object {
        /**
         * Verifies that a host:port is open and accepting connections (HTTP preferred, TCP fallback).
         */
        suspend fun isEndpointReachable(
            host: String,
            port: Int,
            healthPath: String = "/"
        ): SaeCoreHealthResult = withContext(Dispatchers.IO) {
            if (host.isBlank() || port !in 1..65535) {
                return@withContext SaeCoreHealthResult(false, "Invalid host or port", 0L)
            }
            val start = System.currentTimeMillis()
            try {
                val url = URL("http://${host.trim()}:$port$healthPath")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 1800
                    readTimeout = 1800
                    requestMethod = "GET"
                    instanceFollowRedirects = true
                }
                val code = conn.responseCode
                conn.disconnect()
                val latency = System.currentTimeMillis() - start
                SaeCoreHealthResult(true, "HTTP $code at $host:$port", latency)
            } catch (_: Exception) {
                try {
                    Socket().use { socket ->
                        socket.connect(InetSocketAddress(host.trim(), port), 1500)
                    }
                    val latency = System.currentTimeMillis() - start
                    SaeCoreHealthResult(true, "Port $port open on $host", latency)
                } catch (ex: Exception) {
                    SaeCoreHealthResult(
                        false,
                        ex.localizedMessage ?: "Port $port closed or unreachable",
                        System.currentTimeMillis() - start
                    )
                }
            }
        }
    }
}
