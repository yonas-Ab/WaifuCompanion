package com.sae.waifucompanion

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView

private const val VIEWPORT_FIT_SCRIPT = """
    (function() {
        var meta = document.querySelector('meta[name="viewport"]');
        if (!meta) {
            meta = document.createElement('meta');
            meta.name = 'viewport';
            meta.content = 'width=device-width, initial-scale=1.0, viewport-fit=cover';
            if (document.head) {
                document.head.appendChild(meta);
            }
        }
        window.dispatchEvent(new Event('resize'));
    })();
"""

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WaifuDisplayScreen(
    url: String,
    reloadTrigger: Long,
    onWebViewCreated: (WebView) -> Unit = {},
    onOpenConnectionSettings: () -> Unit = {}
) {
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var webProgress by remember { mutableIntStateOf(0) }
    var lastLoadedUrl by remember { mutableStateOf<String?>(null) }
    var lastReloadTrigger by remember { mutableLongStateOf(reloadTrigger) }
    var connectionError by remember { mutableStateOf<String?>(null) }
    var canGoBack by remember { mutableStateOf(false) }

    BackHandler(enabled = canGoBack && connectionError == null) {
        webViewInstance?.let { webView ->
            if (webView.canGoBack()) {
                webView.goBack()
            } else {
                canGoBack = false
            }
        }
    }

    LaunchedEffect(webViewInstance, url, reloadTrigger) {
        val webView = webViewInstance ?: return@LaunchedEffect
        val urlChanged = lastLoadedUrl != url
        val reloadRequested = lastReloadTrigger != reloadTrigger
        if (urlChanged || reloadRequested) {
            lastLoadedUrl = url
            lastReloadTrigger = reloadTrigger
            connectionError = null
            webView.loadUrl(url)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clipToBounds()
            .background(MaterialTheme.colorScheme.background)
    ) {
        AndroidView(
            modifier = Modifier
                .fillMaxSize()
                .clipToBounds(),
            factory = { context ->
                WebView(context).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setBackgroundColor(Color.TRANSPARENT)
                    setLayerType(View.LAYER_TYPE_HARDWARE, null)
                    isVerticalScrollBarEnabled = true
                    isHorizontalScrollBarEnabled = false
                    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS

                    settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        databaseEnabled = true
                        allowContentAccess = true
                        useWideViewPort = true
                        loadWithOverviewMode = true
                        setSupportZoom(true)
                        builtInZoomControls = true
                        displayZoomControls = false
                        textZoom = 100
                        cacheMode = WebSettings.LOAD_DEFAULT
                    }

                    addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
                        val widthChanged = (right - left) != (oldRight - oldLeft)
                        val heightChanged = (bottom - top) != (oldBottom - oldTop)
                        if (widthChanged || heightChanged) {
                            post {
                                evaluateJavascript(
                                    "window.dispatchEvent(new Event('resize'));",
                                    null
                                )
                            }
                        }
                    }

                    webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, startedUrl: String?, favicon: Bitmap?) {
                            super.onPageStarted(view, startedUrl, favicon)
                            connectionError = null
                            canGoBack = view?.canGoBack() == true
                        }

                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            super.onPageFinished(view, finishedUrl)
                            canGoBack = view?.canGoBack() == true
                            view?.evaluateJavascript(VIEWPORT_FIT_SCRIPT, null)
                        }

                        override fun doUpdateVisitedHistory(view: WebView?, visitedUrl: String?, isReload: Boolean) {
                            super.doUpdateVisitedHistory(view, visitedUrl, isReload)
                            canGoBack = view?.canGoBack() == true
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            super.onReceivedError(view, request, error)
                            if (request?.isForMainFrame == true) {
                                val desc = error?.description?.toString()?.takeIf { it.isNotBlank() }
                                    ?: "Unable to reach server"
                                connectionError = desc
                            }
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onPermissionRequest(request: PermissionRequest?) {
                            // Native SpeechController owns microphone capture; do not auto-grant WebView mic.
                            request?.deny()
                        }

                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            webProgress = newProgress
                        }

                        override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                            consoleMessage?.let {
                                val level = when (it.messageLevel()) {
                                    ConsoleMessage.MessageLevel.ERROR -> LogLevel.ERROR
                                    ConsoleMessage.MessageLevel.WARNING -> LogLevel.WARNING
                                    else -> LogLevel.INFO
                                }
                                ConsoleLogManager.addLog(
                                    level = level,
                                    message = it.message(),
                                    sourceId = it.sourceId() ?: "inline",
                                    lineNumber = it.lineNumber()
                                )
                            }
                            return true
                        }
                    }

                    webViewInstance = this
                    onWebViewCreated(this)
                }
            }
        )

        if (webProgress in 1..99 && connectionError == null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(webProgress / 100f)
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }

        AnimatedVisibility(
            visible = connectionError != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(24.dp),
                contentAlignment = Alignment.Center
            ) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 460.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.CloudOff,
                            contentDescription = "Server offline",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(48.dp)
                        )
                        Text(
                            text = "Companion Server Unreachable",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Could not connect to $url\n(${connectionError.orEmpty()})",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Text(
                            text = "Start the Sae web server in Termux or on your computer, or update your IP and port in Connection Settings.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenConnectionSettings,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("open_connection_settings_button")
                            ) {
                                Icon(
                                    imageVector = AppIcons.SettingsEthernet,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Settings")
                            }
                            Button(
                                onClick = {
                                    connectionError = null
                                    webViewInstance?.loadUrl(url)
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .testTag("retry_connection_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.size(6.dp))
                                Text("Retry")
                            }
                        }
                    }
                }
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose { webViewInstance?.stopLoading() }
    }
}

fun forwardSaeCoreResponseToWebView(
    webView: WebView?,
    messageId: String?,
    userText: String,
    assistantText: String
) {
    if (webView == null || assistantText.isBlank()) return
    val payload = org.json.JSONObject().apply {
        put("message_id", messageId ?: "")
        put("user_text", userText)
        put("text", assistantText)
    }.toString()
    val js = """
        (function() {
            var detail = $payload;
            if (typeof window.onSaeCoreResponse === 'function') {
                window.onSaeCoreResponse(detail);
            }
            window.dispatchEvent(new CustomEvent('sae:response', { detail: detail }));
        })();
    """.trimIndent()
    webView.post {
        webView.evaluateJavascript(js, null)
    }
}

fun sendSttToSaeWebView(webView: WebView, transcript: String) {
    val clean = transcript.trim()
    if (clean.isEmpty()) return

    val quoted = org.json.JSONObject.quote(clean)
    val js = """
        (function(text) {
            if (typeof window.saeReceiveSTT === 'function') {
                window.saeReceiveSTT(text);
                return;
            }
            if (window.sae && typeof window.sae.sendMessage === 'function') {
                window.sae.sendMessage(text);
                return;
            }
            var input = document.getElementById('chat-input');
            var send = document.getElementById('chat-send');
            if (input && send) {
                input.value = text;
                input.dispatchEvent(new Event('input', { bubbles: true }));
                send.click();
            }
        })($quoted);
    """.trimIndent()

    webView.post {
        webView.evaluateJavascript(js, null)
    }
}
