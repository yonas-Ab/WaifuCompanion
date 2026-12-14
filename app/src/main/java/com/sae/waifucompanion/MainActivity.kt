package com.sae.waifucompanion

import android.content.Intent
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.sae.network.SaeCoreClient
import com.sae.network.SaeCoreConfig
import com.sae.speech.controller.SpeechController
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

sealed class NavigationItem(val route: String, val title: String, val icon: ImageVector) {
    object Waifu : NavigationItem("waifu", "Companion", Icons.Default.Face)
    object Connection : NavigationItem("connection", "Connection", AppIcons.Wifi)
    object Console : NavigationItem("console", "Logs", AppIcons.BugReport)
    object Advanced : NavigationItem("advanced", "Settings", Icons.Default.Settings)
}

class MainActivity : ComponentActivity() {
    private lateinit var settingsRepository: SettingsRepository
    private lateinit var speechController: SpeechController
    private lateinit var saeCoreClient: SaeCoreClient

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        settingsRepository = SettingsRepository(applicationContext)
        speechController = SpeechController(applicationContext)
        saeCoreClient = SaeCoreClient()

        setContent {
            val isDarkTheme by settingsRepository.isDarkThemeFlow.collectAsState(initial = true)
            val keepScreenOn by settingsRepository.keepScreenOnFlow.collectAsState(initial = false)
            val autoOverlayOnMinimize by settingsRepository.autoOverlayOnMinimizeFlow.collectAsState(initial = false)
            val selectedEngineId by settingsRepository.selectedSpeechEngineFlow.collectAsState(
                initial = speechController.registry.defaultFactory().engineId
            )
            var sharedWebView by remember { mutableStateOf<WebView?>(null) }
            val lifecycleOwner = LocalLifecycleOwner.current

            LaunchedEffect(selectedEngineId) {
                val chosen = speechController.registry.getById(selectedEngineId)
                val resolvedId = if (chosen != null && chosen.isRuntimeAvailable()) {
                    chosen.engineId
                } else {
                    speechController.registry.defaultFactory().engineId
                }
                speechController.selectEngine(resolvedId)
            }

            LaunchedEffect(Unit) {
                saeCoreClient.completedResponses.collectLatest { turn ->
                    forwardSaeCoreResponseToWebView(
                        webView = sharedWebView,
                        messageId = turn.messageId,
                        userText = turn.userText,
                        assistantText = turn.assistantText
                    )
                }
            }

            DisposableEffect(lifecycleOwner, autoOverlayOnMinimize) {
                val observer = LifecycleEventObserver { _, event ->
                    when (event) {
                        Lifecycle.Event.ON_START -> {
                            // Automatically close the floating window when entering the main app.
                            if (FloatingWaifuService.isRunning.value) {
                                stopService(Intent(this@MainActivity, FloatingWaifuService::class.java))
                            }
                        }
                        Lifecycle.Event.ON_STOP -> {
                            // Free microphone & inference RAM when leaving the foreground.
                            speechController.releaseEngine()

                            if (autoOverlayOnMinimize &&
                                !isChangingConfigurations &&
                                Settings.canDrawOverlays(this@MainActivity) &&
                                !FloatingWaifuService.isRunning.value
                            ) {
                                lifecycleScope.launch {
                                    val ip = settingsRepository.serverIpFlow.first()
                                    val port = settingsRepository.serverPortFlow.first().toIntOrNull()
                                    if (port != null &&
                                        SaeCoreClient.isEndpointReachable(ip, port).isReachable
                                    ) {
                                        ContextCompat.startForegroundService(
                                            this@MainActivity,
                                            Intent(this@MainActivity, FloatingWaifuService::class.java)
                                        )
                                    }
                                }
                            }
                        }
                        else -> Unit
                    }
                }
                lifecycleOwner.lifecycle.addObserver(observer)
                onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
            }

            LaunchedEffect(isDarkTheme) {
                if (isDarkTheme) {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT),
                        navigationBarStyle = SystemBarStyle.dark(AndroidColor.TRANSPARENT)
                    )
                } else {
                    enableEdgeToEdge(
                        statusBarStyle = SystemBarStyle.light(
                            AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT
                        ),
                        navigationBarStyle = SystemBarStyle.light(
                            AndroidColor.TRANSPARENT,
                            AndroidColor.TRANSPARENT
                        )
                    )
                }
            }

            LaunchedEffect(keepScreenOn) {
                if (keepScreenOn) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                }
            }

            val colorScheme = if (isDarkTheme) darkColorScheme() else lightColorScheme()
            MaterialTheme(colorScheme = colorScheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    MainAppScaffold(
                        repository = settingsRepository,
                        speechController = speechController,
                        saeCoreClient = saeCoreClient,
                        onAttachWebView = { sharedWebView = it },
                        currentWebView = sharedWebView
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::speechController.isInitialized) {
            speechController.releaseEngine()
        }
        if (::saeCoreClient.isInitialized) {
            saeCoreClient.release()
        }
    }
}

@Composable
fun MainAppScaffold(
    repository: SettingsRepository,
    speechController: SpeechController,
    saeCoreClient: SaeCoreClient,
    onAttachWebView: (WebView) -> Unit,
    currentWebView: WebView?
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val ip by repository.serverIpFlow.collectAsState(initial = "127.0.0.1")
    val port by repository.serverPortFlow.collectAsState(initial = "8000")
    val saeCoreHost by repository.saeCoreHostFlow.collectAsState(initial = SaeCoreConfig.DEFAULT_HOST)
    val saeCorePortStr by repository.saeCorePortFlow.collectAsState(initial = SaeCoreConfig.DEFAULT_PORT.toString())
    val saeCoreUseTls by repository.saeCoreUseTlsFlow.collectAsState(initial = false)

    val saeCoreConfig = remember(saeCoreHost, saeCorePortStr, saeCoreUseTls) {
        SaeCoreConfig(
            host = saeCoreHost,
            port = saeCorePortStr.toIntOrNull() ?: SaeCoreConfig.DEFAULT_PORT,
            useTls = saeCoreUseTls
        )
    }

    LaunchedEffect(saeCoreConfig) {
        saeCoreClient.connect(saeCoreConfig)
    }

    val saeCoreState by saeCoreClient.connectionState.collectAsState()
    val assistantTurn by saeCoreClient.assistantTurn.collectAsState()
    val pendingTranscript by saeCoreClient.pendingTranscript.collectAsState()
    val isOverlayRunning by FloatingWaifuService.isRunning.collectAsState()

    val currentTargetUrl = "http://$ip:$port"
    var reloadTrigger by remember { mutableLongStateOf(0L) }
    var isBottomBarHidden by remember { mutableStateOf(false) }

    val navItems = listOf(
        NavigationItem.Waifu,
        NavigationItem.Connection,
        NavigationItem.Console,
        NavigationItem.Advanced
    )

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val toggleFloatingOverlay: () -> Unit = {
        if (isOverlayRunning) {
            context.stopService(Intent(context, FloatingWaifuService::class.java))
        } else if (!Settings.canDrawOverlays(context)) {
            context.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:${context.packageName}")
                )
            )
        } else {
            scope.launch {
                val portNum = port.toIntOrNull()
                val reachable = portNum != null &&
                    SaeCoreClient.isEndpointReachable(ip, portNum).isReachable
                if (!reachable) {
                    Toast.makeText(
                        context,
                        "Cannot start floating window: $ip:$port is closed or Sae is not running.",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    ContextCompat.startForegroundService(
                        context,
                        Intent(context, FloatingWaifuService::class.java)
                    )
                }
            }
        }
    }

    val isOnWaifuScreen = currentRoute == null || currentRoute == NavigationItem.Waifu.route
    LaunchedEffect(isOnWaifuScreen) {
        if (!isOnWaifuScreen && isBottomBarHidden) {
            isBottomBarHidden = false
        }
    }

    BackHandler(enabled = isOnWaifuScreen && isBottomBarHidden) {
        isBottomBarHidden = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                )
            )
    ) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .then(
                    if (isBottomBarHidden) {
                        Modifier.windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                        )
                    } else {
                        Modifier
                    }
                )
                .clipToBounds()
        ) {
            NavHost(
                navController = navController,
                startDestination = NavigationItem.Waifu.route,
                modifier = Modifier
                    .fillMaxSize()
                    .clipToBounds()
            ) {
                composable(NavigationItem.Waifu.route) {
                    WaifuDisplayScreen(
                        url = currentTargetUrl,
                        reloadTrigger = reloadTrigger,
                        onWebViewCreated = onAttachWebView,
                        onOpenConnectionSettings = {
                            navigateToTab(NavigationItem.Connection.route)
                        }
                    )
                }
                composable(NavigationItem.Connection.route) {
                    ConnectionSettingsScreen(
                        repository = repository,
                        saeCoreClient = saeCoreClient,
                        currentWebView = currentWebView,
                        onReloadRequested = { reloadTrigger = System.currentTimeMillis() }
                    )
                }
                composable(NavigationItem.Console.route) {
                    WebConsoleLogScreen()
                }
                composable(NavigationItem.Advanced.route) {
                    AdvancedSettingsScreen(
                        repository = repository,
                        speechController = speechController
                    )
                }
            }

            if (isOnWaifuScreen && isBottomBarHidden) {
                Surface(
                    onClick = { isBottomBarHidden = false },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.85f),
                    tonalElevation = 4.dp,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .height(48.dp)
                        .testTag("show_bottom_menu_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 12.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.FullscreenExit,
                            contentDescription = "Show bottom navigation menu",
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "Menu",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }

        if (isOnWaifuScreen && !isBottomBarHidden) {
            HoldToTalkPanel(
                speechController = speechController,
                saeCoreState = saeCoreState,
                assistantTurn = assistantTurn,
                pendingTranscript = pendingTranscript,
                saeCoreConfig = saeCoreConfig,
                onSendFinalTranscript = { _, text, _ ->
                    val webView = currentWebView
                    if (webView != null) {
                        sendSttToSaeWebView(webView, text)
                    } else {
                        Toast.makeText(
                            context,
                            "Companion WebView is not ready yet.",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                },
                onRetryPending = { saeCoreClient.retryPendingTranscript() },
                onDiscardPending = { saeCoreClient.discardPendingTranscript() },
                onCancelAssistantTurn = { saeCoreClient.cancelActiveTurn() },
                onOpenSpeechSettings = { navigateToTab(NavigationItem.Advanced.route) }
            )
        }

        if (!isBottomBarHidden) {
            CompactBottomNavigationBar(
                navItems = navItems,
                currentRoute = currentRoute,
                showCompanionActions = isOnWaifuScreen,
                isOverlayRunning = isOverlayRunning,
                onNavigate = navigateToTab,
                onReloadPage = { reloadTrigger = System.currentTimeMillis() },
                onToggleOverlay = toggleFloatingOverlay,
                onHideBottomBar = { isBottomBarHidden = true }
            )
        }
    }
}

@Composable
private fun CompactBottomNavigationBar(
    navItems: List<NavigationItem>,
    currentRoute: String?,
    showCompanionActions: Boolean,
    isOverlayRunning: Boolean,
    onNavigate: (String) -> Unit,
    onReloadPage: () -> Unit,
    onToggleOverlay: () -> Unit,
    onHideBottomBar: () -> Unit
) {
    var quickActionsExpanded by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.surfaceContainer,
        tonalElevation = 3.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
        ) {
            HorizontalDivider(
                thickness = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                navItems.forEach { item ->
                    val selected = currentRoute == item.route
                    val interactionSource = remember { MutableInteractionSource() }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable(
                                interactionSource = interactionSource,
                                indication = ripple(bounded = true),
                                onClick = { onNavigate(item.route) }
                            )
                            .testTag("nav_item_${item.route}"),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) {
                                            MaterialTheme.colorScheme.secondaryContainer
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 0f)
                                        }
                                    )
                                    .padding(horizontal = 12.dp, vertical = 2.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = item.title,
                                    modifier = Modifier.size(20.dp),
                                    tint = if (selected) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                            }
                            Spacer(modifier = Modifier.height(2.dp))
                            Text(
                                text = item.title,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (showCompanionActions) {
                    Box {
                        IconButton(
                            onClick = { quickActionsExpanded = true },
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("quick_actions_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.MoreVert,
                                contentDescription = "Companion quick actions",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = quickActionsExpanded,
                            onDismissRequest = { quickActionsExpanded = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Reload Page") },
                                leadingIcon = {
                                    Icon(Icons.Default.Refresh, contentDescription = null)
                                },
                                onClick = {
                                    quickActionsExpanded = false
                                    onReloadPage()
                                },
                                modifier = Modifier.testTag("quick_action_reload")
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (isOverlayRunning) "Stop Floating Overlay" else "Pop Out Overlay"
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (isOverlayRunning) {
                                            AppIcons.StopCircle
                                        } else {
                                            AppIcons.PictureInPictureAlt
                                        },
                                        contentDescription = null
                                    )
                                },
                                onClick = {
                                    quickActionsExpanded = false
                                    onToggleOverlay()
                                },
                                modifier = Modifier.testTag("quick_action_overlay")
                            )
                            DropdownMenuItem(
                                text = { Text("Hide Bottom Menu") },
                                leadingIcon = {
                                    Icon(AppIcons.Fullscreen, contentDescription = null)
                                },
                                onClick = {
                                    quickActionsExpanded = false
                                    onHideBottomBar()
                                },
                                modifier = Modifier.testTag("quick_action_fullscreen")
                            )
                        }
                    }

                    IconButton(
                        onClick = onHideBottomBar,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("hide_bottom_menu_button")
                    ) {
                        Icon(
                            imageVector = AppIcons.Fullscreen,
                            contentDescription = "Hide bottom menu for fullscreen WebView",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
