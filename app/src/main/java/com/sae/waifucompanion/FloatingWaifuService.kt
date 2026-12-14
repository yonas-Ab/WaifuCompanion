package com.sae.waifucompanion

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.webkit.PermissionRequest
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.sae.network.EndpointChecker
import com.sae.speech.controller.SpeechController
import com.sae.speech.controller.SpeechSessionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs

class FloatingWaifuService : Service() {

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private lateinit var windowManager: WindowManager
    private lateinit var repository: SettingsRepository
    private lateinit var speechController: SpeechController

    private var rootView: FrameLayout? = null
    private var webView: WebView? = null
    private var params: WindowManager.LayoutParams? = null
    private var header: LinearLayout? = null
    private var resizeHandle: ImageButton? = null
    private var holdToTalkButton: TextView? = null
    private var restoreButton: ImageButton? = null

    private var normalWidth = 0
    private var normalHeight = 0
    private var isMinimized = false
    private var isPassThrough = false
    private var isPttDragCancelling = false

    companion object {
        const val ACTION_STOP_OVERLAY = "com.sae.waifucompanion.STOP_OVERLAY"
        const val ACTION_LOCK_OVERLAY = "com.sae.waifucompanion.LOCK_OVERLAY"
        const val ACTION_UNLOCK_OVERLAY = "com.sae.waifucompanion.UNLOCK_OVERLAY"
        private const val NOTIFICATION_CHANNEL_ID = "sae_overlay_channel"
        private const val NOTIFICATION_ID = 4040

        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        _isRunning.value = true
        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        repository = SettingsRepository(applicationContext)
        speechController = SpeechController(applicationContext)
        startForeground(NOTIFICATION_ID, buildNotification(isLocked = false))

        // Do not start or keep the floating window unless the configured Sae server port is open.
        serviceScope.launch {
            val ip = repository.serverIpFlow.first()
            val portStr = repository.serverPortFlow.first()
            val path = repository.serverPathFlow.first()
            val port = portStr.toIntOrNull()
            if (port == null || !EndpointChecker.isEndpointReachable(ip, port, path).isReachable) {
                stopSelf()
                return@launch
            }
            createFloatingView(SettingsRepository.buildFrontendUrl(ip, portStr, path))
            observeOverlaySettings()
            observeSpeechState()
        }
    }

    private fun buildNotification(isLocked: Boolean): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "sae Floating Overlay",
                NotificationManager.IMPORTANCE_LOW
            )
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, FloatingWaifuService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val activityPendingIntent = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )

        val toggleActionIntent = Intent(this, FloatingWaifuService::class.java).apply {
            action = if (isLocked) ACTION_UNLOCK_OVERLAY else ACTION_LOCK_OVERLAY
        }
        val togglePendingIntent = PendingIntent.getService(
            this, if (isLocked) 1 else 2, toggleActionIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val toggleLabel = if (isLocked) "Overlay Mode" else "Passthrough"
        val toggleIcon = if (isLocked) {
            android.R.drawable.ic_partial_secure
        } else {
            android.R.drawable.ic_lock_idle_lock
        }

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle("sae Floating Companion")
            .setContentText(
                if (isLocked) {
                    "Passthrough ON — touches go through. Tap Overlay Mode to interact."
                } else {
                    "Overlay Mode ON — tap Passthrough to lock & click behind."
                }
            )
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentIntent(activityPendingIntent)
            .addAction(toggleIcon, toggleLabel, togglePendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Close", stopPendingIntent)
            .setOngoing(true)
            .build()
    }

    private fun refreshNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, buildNotification(isPassThrough))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_OVERLAY -> {
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_LOCK_OVERLAY -> {
                serviceScope.launch {
                    repository.setOverlayPassThrough(true)
                }
            }
            ACTION_UNLOCK_OVERLAY -> {
                serviceScope.launch {
                    repository.setOverlayPassThrough(false)
                }
            }
        }
        return START_STICKY
    }

    private fun observeOverlaySettings() {
        serviceScope.launch {
            repository.overlayOpacityFlow.collectLatest { opacity ->
                val root = rootView ?: return@collectLatest
                val windowParams = params ?: return@collectLatest
                windowParams.alpha = opacity
                if (root.isAttachedToWindow) {
                    windowManager.updateViewLayout(root, windowParams)
                }
            }
        }

        serviceScope.launch {
            repository.overlayPassThroughFlow.collectLatest { locked ->
                isPassThrough = locked
                applyPassThroughState(locked)
                refreshNotification()
            }
        }

        serviceScope.launch {
            repository.selectedSpeechEngineFlow.collectLatest { engineId ->
                val chosen = speechController.registry.getById(engineId)
                val resolvedId = if (chosen != null && chosen.isRuntimeAvailable()) {
                    chosen.engineId
                } else {
                    speechController.registry.defaultFactory().engineId
                }
                speechController.selectEngine(resolvedId)
            }
        }

        serviceScope.launch {
            repository.pauseSttDuringPlaybackFlow.collectLatest { pauseEnabled ->
                speechController.pauseDuringAudioPlayback = pauseEnabled
            }
        }
    }

    private fun observeSpeechState() {
        serviceScope.launch {
            speechController.sessionState.collectLatest { state ->
                if (state is SpeechSessionState.Error) {
                    Toast.makeText(applicationContext, state.message, Toast.LENGTH_SHORT).show()
                    speechController.clearError()
                }
                updateHoldToTalkButtonUi(state)
            }
        }
    }

    private fun updateHoldToTalkButtonUi(state: SpeechSessionState) {
        val btn = holdToTalkButton ?: return
        when {
            isPttDragCancelling -> {
                btn.text = "Release to Cancel"
                btn.background = pttPillBackground(Color.argb(235, 165, 36, 48), Color.argb(220, 255, 160, 165))
            }
            state is SpeechSessionState.Initializing -> {
                btn.text = "Preparing STT..."
                btn.background = pttPillBackground(Color.argb(225, 58, 52, 92), Color.argb(200, 195, 185, 255))
            }
            state is SpeechSessionState.PausedForAudio -> {
                btn.text = "Paused (Audio Playing)..."
                btn.background = pttPillBackground(Color.argb(225, 82, 64, 34), Color.argb(200, 255, 210, 130))
            }
            state is SpeechSessionState.Recording -> {
                val partial = state.partialText.trim()
                btn.text = if (partial.isEmpty()) {
                    "Listening... Release to Send"
                } else {
                    "\"$partial\" • Release"
                }
                btn.background = pttPillBackground(Color.argb(235, 138, 42, 68), Color.argb(220, 255, 180, 196))
            }
            state is SpeechSessionState.Finalizing -> {
                btn.text = "Sending..."
                btn.background = pttPillBackground(Color.argb(225, 42, 82, 118), Color.argb(210, 168, 218, 255))
            }
            else -> {
                btn.text = "Hold to Talk"
                btn.background = pttPillBackground(Color.argb(220, 26, 34, 62), Color.argb(180, 130, 165, 255))
            }
        }
    }

    private fun applyPassThroughState(locked: Boolean) {
        val root = rootView ?: return
        val windowParams = params ?: return
        if (locked) {
            if (speechController.isSpeechActive()) {
                speechController.cancelHoldToTalk()
            }
            windowParams.flags = windowParams.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            if (!isMinimized) {
                header?.visibility = View.GONE
                resizeHandle?.visibility = View.GONE
                holdToTalkButton?.visibility = View.GONE
            }
        } else {
            windowParams.flags = windowParams.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            if (!isMinimized) {
                header?.visibility = View.VISIBLE
                resizeHandle?.visibility = View.VISIBLE
                holdToTalkButton?.visibility = View.VISIBLE
            }
        }
        if (root.isAttachedToWindow) {
            windowManager.updateViewLayout(root, windowParams)
        }
    }

    @SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
    private fun createFloatingView(targetUrl: String) {
        val layoutFlag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }
        val metrics = resources.displayMetrics
        val windowParams = WindowManager.LayoutParams(
            (metrics.widthPixels * 0.78f).toInt().coerceAtMost(metrics.widthPixels),
            (metrics.heightPixels * 0.64f).toInt().coerceAtMost(metrics.heightPixels),
            layoutFlag,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = dp(24)
            y = dp(80)
        }
        params = windowParams
        normalWidth = windowParams.width
        normalHeight = windowParams.height

        val root = FrameLayout(this)
        rootView = root
        val web = WebView(this).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setLayerType(View.LAYER_TYPE_HARDWARE, null)
            settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                mediaPlaybackRequiresUserGesture = false
                allowFileAccess = false
                cacheMode = WebSettings.LOAD_DEFAULT
            }
            webViewClient = WebViewClient()
            webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest?) {
                    // Microphone capture is owned exclusively by the native speech subsystem.
                    request?.deny()
                }
            }
        }
        webView = web
        root.addView(
            web,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val toolbar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.argb(220, 20, 24, 40))
        }
        val moveHandle = TextView(this).apply {
            text = "⠿  Move"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            contentDescription = "Drag to move floating companion"
        }
        toolbar.addView(moveHandle, LinearLayout.LayoutParams(0, dp(48), 1f))

        val passthroughBtn = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_lock_idle_lock)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Switch to passthrough mode"
            setOnClickListener {
                serviceScope.launch {
                    repository.setOverlayPassThrough(true)
                }
                Toast.makeText(
                    applicationContext,
                    "Passthrough ON — tap Overlay Mode in notification to interact again.",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        toolbar.addView(passthroughBtn, LinearLayout.LayoutParams(dp(48), dp(48)))

        val minimize = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_view)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Minimize floating companion"
        }
        toolbar.addView(minimize, LinearLayout.LayoutParams(dp(48), dp(48)))

        val close = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_close_clear_cancel)
            setBackgroundColor(Color.TRANSPARENT)
            contentDescription = "Close floating companion"
            setOnClickListener { stopSelf() }
        }
        toolbar.addView(close, LinearLayout.LayoutParams(dp(48), dp(48)))
        header = toolbar
        root.addView(
            toolbar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                dp(48),
                Gravity.TOP
            )
        )

        val pttBtn = TextView(this).apply {
            text = "Hold to Talk"
            textSize = 13f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(16), 0, dp(16), 0)
            background = pttPillBackground(Color.argb(220, 26, 34, 62), Color.argb(180, 130, 165, 255))
            contentDescription = "Hold to talk and send speech to companion"
        }
        holdToTalkButton = pttBtn
        val pttLayoutParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            dp(48),
            Gravity.BOTTOM or Gravity.START
        ).apply {
            leftMargin = dp(8)
            bottomMargin = dp(6)
            rightMargin = dp(60)
        }
        root.addView(pttBtn, pttLayoutParams)

        val resize = ImageButton(this).apply {
            setImageResource(android.R.drawable.ic_menu_crop)
            setBackgroundColor(Color.argb(210, 20, 24, 40))
            contentDescription = "Resize floating companion"
        }
        resizeHandle = resize
        root.addView(resize, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.END))

        val restore = ImageButton(this).apply {
            contentDescription = "Restore floating companion"
            visibility = View.GONE
            background = circleBackground()
        }
        restoreButton = restore
        root.addView(restore, FrameLayout.LayoutParams(dp(68), dp(68), Gravity.CENTER))

        val cancelThresholdPx = dp(64).toFloat()
        var pttDownX = 0f
        var pttDownY = 0f
        var pttSessionActive = false
        pttBtn.setOnTouchListener { view, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (!speechController.hasRecordAudioPermission()) {
                        Toast.makeText(
                            applicationContext,
                            "Microphone permission is required. Enable it in Settings.",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnTouchListener true
                    }
                    pttDownX = event.rawX
                    pttDownY = event.rawY
                    isPttDragCancelling = false
                    pttSessionActive = true
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    speechController.beginHoldToTalk(
                        onPartialPreview = { partial ->
                            webView?.let { targetWebView ->
                                previewSttInSaeWebView(targetWebView, partial)
                            }
                        },
                        onChunkFinalized = { _, finalText ->
                            webView?.let { targetWebView ->
                                sendSttToSaeWebView(targetWebView, finalText)
                            }
                        }
                    )
                    updateHoldToTalkButtonUi(speechController.sessionState.value)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!pttSessionActive) return@setOnTouchListener true
                    val dx = event.rawX - pttDownX
                    val dy = event.rawY - pttDownY
                    val shouldCancel = dy < -cancelThresholdPx || dx < -cancelThresholdPx
                    if (shouldCancel != isPttDragCancelling) {
                        isPttDragCancelling = shouldCancel
                        updateHoldToTalkButtonUi(speechController.sessionState.value)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!pttSessionActive) return@setOnTouchListener true
                    pttSessionActive = false
                    val shouldCancel = isPttDragCancelling
                    isPttDragCancelling = false
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    if (shouldCancel) {
                        speechController.cancelHoldToTalk()
                    } else {
                        speechController.finishHoldToTalk { _, finalText ->
                            webView?.let { targetWebView ->
                                sendSttToSaeWebView(targetWebView, finalText)
                            }
                        }
                    }
                    updateHoldToTalkButtonUi(speechController.sessionState.value)
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    pttSessionActive = false
                    isPttDragCancelling = false
                    speechController.cancelHoldToTalk()
                    updateHoldToTalkButtonUi(speechController.sessionState.value)
                    true
                }
                else -> false
            }
        }

        var dragX = 0
        var dragY = 0
        var touchX = 0f
        var touchY = 0f
        val dragListener = View.OnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    dragX = windowParams.x
                    dragY = windowParams.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    windowParams.x = (dragX + (event.rawX - touchX).toInt())
                        .coerceIn(0, (metrics.widthPixels - windowParams.width).coerceAtLeast(0))
                    windowParams.y = (dragY + (event.rawY - touchY).toInt())
                        .coerceIn(0, (metrics.heightPixels - windowParams.height).coerceAtLeast(0))
                    windowManager.updateViewLayout(root, windowParams)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }
        moveHandle.setOnTouchListener(dragListener)

        var startWidth = 0
        var startHeight = 0
        var startX = 0f
        var startY = 0f
        resize.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    startWidth = windowParams.width
                    startHeight = windowParams.height
                    startX = event.rawX
                    startY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    windowParams.width = (startWidth + (event.rawX - startX).toInt())
                        .coerceIn(dp(220), metrics.widthPixels)
                    windowParams.height = (startHeight + (event.rawY - startY).toInt())
                        .coerceIn(dp(280), metrics.heightPixels)
                    windowManager.updateViewLayout(root, windowParams)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    normalWidth = windowParams.width
                    normalHeight = windowParams.height
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        minimize.setOnClickListener {
            if (speechController.isSpeechActive()) {
                speechController.cancelHoldToTalk()
            }
            normalWidth = windowParams.width
            normalHeight = windowParams.height
            isMinimized = true
            web.visibility = View.GONE
            toolbar.visibility = View.GONE
            resize.visibility = View.GONE
            pttBtn.visibility = View.GONE
            restore.visibility = View.VISIBLE
            windowParams.width = dp(68)
            windowParams.height = dp(68)
            root.background = circleBackground()
            windowManager.updateViewLayout(root, windowParams)
        }

        var miniDownX = 0f
        var miniDownY = 0f
        var miniWindowX = 0
        var miniWindowY = 0
        var miniMoved = false
        restore.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    miniDownX = event.rawX
                    miniDownY = event.rawY
                    miniWindowX = windowParams.x
                    miniWindowY = windowParams.y
                    miniMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - miniDownX).toInt()
                    val dy = (event.rawY - miniDownY).toInt()
                    if (abs(dx) > dp(6) || abs(dy) > dp(6)) miniMoved = true
                    if (miniMoved) {
                        windowParams.x = (miniWindowX + dx).coerceIn(
                            0,
                            (metrics.widthPixels - windowParams.width).coerceAtLeast(0)
                        )
                        windowParams.y = (miniWindowY + dy).coerceIn(
                            0,
                            (metrics.heightPixels - windowParams.height).coerceAtLeast(0)
                        )
                        windowManager.updateViewLayout(root, windowParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!miniMoved && isMinimized) restoreFloatingView()
                    true
                }
                MotionEvent.ACTION_CANCEL -> true
                else -> false
            }
        }

        web.loadUrl(targetUrl)
        windowManager.addView(root, windowParams)
    }

    private fun restoreFloatingView() {
        val root = rootView ?: return
        val windowParams = params ?: return
        isMinimized = false
        root.background = null
        webView?.visibility = View.VISIBLE
        if (!isPassThrough) {
            header?.visibility = View.VISIBLE
            resizeHandle?.visibility = View.VISIBLE
            holdToTalkButton?.visibility = View.VISIBLE
        }
        restoreButton?.visibility = View.GONE
        windowParams.width = normalWidth
        windowParams.height = normalHeight
        windowManager.updateViewLayout(root, windowParams)
    }

    private fun pttPillBackground(fillColor: Int, strokeColor: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        cornerRadius = dp(24).toFloat()
        setColor(fillColor)
        setStroke(dp(1), strokeColor)
    }

    private fun circleBackground() = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(Color.rgb(38, 48, 82))
        setStroke(dp(2), Color.WHITE)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        super.onDestroy()
        _isRunning.value = false
        speechController.releaseEngine()
        serviceScope.cancel()
        rootView?.let { if (it.isAttachedToWindow) windowManager.removeView(it) }
        webView?.destroy()
        webView = null
        rootView = null
        params = null
    }
}
