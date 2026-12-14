package com.sae.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL

data class EndpointCheckResult(
    val isReachable: Boolean,
    val statusDetail: String,
    val latencyMs: Long
)

object EndpointChecker {
    /**
     * Verifies that host:port (and optional path) is accepting connections (HTTP preferred, TCP fallback).
     */
    suspend fun isEndpointReachable(
        host: String,
        port: Int,
        path: String = ""
    ): EndpointCheckResult = withContext(Dispatchers.IO) {
        val cleanHost = host.trim()
        if (cleanHost.isBlank() || port !in 1..65535) {
            return@withContext EndpointCheckResult(false, "Invalid host or port", 0L)
        }
        val normalizedPath = path.trim().let {
            when {
                it.isEmpty() -> "/"
                it.startsWith("/") -> it
                else -> "/$it"
            }
        }
        val start = System.currentTimeMillis()
        try {
            val url = URL("http://$cleanHost:$port$normalizedPath")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 1800
                readTimeout = 1800
                requestMethod = "GET"
                instanceFollowRedirects = true
            }
            val code = conn.responseCode
            conn.disconnect()
            val latency = System.currentTimeMillis() - start
            EndpointCheckResult(true, "HTTP $code at $cleanHost:$port$normalizedPath", latency)
        } catch (_: Exception) {
            try {
                Socket().use { socket ->
                    socket.connect(InetSocketAddress(cleanHost, port), 1500)
                }
                val latency = System.currentTimeMillis() - start
                EndpointCheckResult(true, "Port $port open on $cleanHost", latency)
            } catch (ex: Exception) {
                EndpointCheckResult(
                    false,
                    ex.localizedMessage ?: "Port $port closed or unreachable",
                    System.currentTimeMillis() - start
                )
            }
        }
    }
}
