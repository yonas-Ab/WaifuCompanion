package com.sae.waifucompanion

import android.annotation.SuppressLint
import android.graphics.Color
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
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
    onWebViewCreated: (WebView) -> Unit = {}
) {
    var webViewInstance by remember { mutableStateOf<WebView?>(null) }
    var webProgress by remember { mutableIntStateOf(0) }
    var lastLoadedUrl by remember { mutableStateOf<String?>(null) }
    var lastReloadTrigger by remember { mutableLongStateOf(reloadTrigger) }

    LaunchedEffect(webViewInstance, url, reloadTrigger) {
        val webView = webViewInstance ?: return@LaunchedEffect
        val urlChanged = lastLoadedUrl != url
        val reloadRequested = lastReloadTrigger != reloadTrigger
        if (urlChanged || reloadRequested) {
            lastLoadedUrl = url
            lastReloadTrigger = reloadTrigger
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
                        override fun onPageFinished(view: WebView?, finishedUrl: String?) {
                            super.onPageFinished(view, finishedUrl)
                            view?.evaluateJavascript(VIEWPORT_FIT_SCRIPT, null)
                        }
                    }

                    webChromeClient = object : WebChromeClient() {
                        override fun onPermissionRequest(request: PermissionRequest?) {
                            request?.let {
                                if (PermissionRequest.RESOURCE_AUDIO_CAPTURE in it.resources) {
                                    it.grant(arrayOf(PermissionRequest.RESOURCE_AUDIO_CAPTURE))
                                } else {
                                    it.grant(it.resources)
                                }
                            }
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

        if (webProgress in 1..99) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(webProgress / 100f)
                    .height(3.dp)
                    .background(MaterialTheme.colorScheme.primary)
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose { webViewInstance?.stopLoading() }
    }
}

