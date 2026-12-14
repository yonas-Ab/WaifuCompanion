package com.sae.waifucompanion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.sae.network.EndpointChecker
import com.sae.speech.controller.SpeechController
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun AdvancedSettingsScreen(
    repository: SettingsRepository,
    speechController: SpeechController
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val isDarkTheme by repository.isDarkThemeFlow.collectAsState(initial = true)
    val keepScreenOn by repository.keepScreenOnFlow.collectAsState(initial = false)
    val pauseSttDuringPlayback by repository.pauseSttDuringPlaybackFlow.collectAsState(initial = true)
    val overlayOpacity by repository.overlayOpacityFlow.collectAsState(initial = 1.0f)
    val overlayPassThrough by repository.overlayPassThroughFlow.collectAsState(initial = false)
    val autoOverlayOnMinimize by repository.autoOverlayOnMinimizeFlow.collectAsState(initial = false)
    val serverIp by repository.serverIpFlow.collectAsState(initial = "127.0.0.1")
    val serverPort by repository.serverPortFlow.collectAsState(initial = "8000")
    val serverPath by repository.serverPathFlow.collectAsState(initial = "")
    val isOverlayRunning by FloatingWaifuService.isRunning.collectAsState()

    var hasAudioPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        )
    }

    var hasNotificationPermission by remember {
        mutableStateOf(
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        )
    }

    var hasOverlayPermission by remember {
        mutableStateOf(Settings.canDrawOverlays(context))
    }

    val audioPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasAudioPermission = granted
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasAudioPermission = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.RECORD_AUDIO
                ) == PackageManager.PERMISSION_GRANTED
                hasNotificationPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.POST_NOTIFICATIONS
                    ) == PackageManager.PERMISSION_GRANTED
                } else {
                    true
                }
                hasOverlayPermission = Settings.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 600.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                "Advanced Settings & Permissions",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            // Native STT Engine & Models
            SpeechModelsSection(
                speechController = speechController,
                repository = repository
            )

            // Runtime Permissions Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Runtime Permissions",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Microphone Access", fontWeight = FontWeight.Medium)
                            Text("Required for native Hold-to-Talk speech recognition", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = hasAudioPermission,
                            onCheckedChange = {
                                if (!hasAudioPermission) {
                                    audioPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                                }
                            },
                            modifier = Modifier.testTag("switch_audio_permission")
                        )
                    }

                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Overlay Notifications", fontWeight = FontWeight.Medium)
                                Text(
                                    "Shows foreground controls & unlock action",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = hasNotificationPermission,
                                onCheckedChange = {
                                    if (!hasNotificationPermission) {
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    }
                                },
                                modifier = Modifier.testTag("switch_notification_permission")
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Display Over Other Apps", fontWeight = FontWeight.Medium)
                            Text("Required for floating transparent waifu", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = hasOverlayPermission,
                            onCheckedChange = {
                                if (!Settings.canDrawOverlays(context)) {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                }
                            },
                            modifier = Modifier.testTag("switch_overlay_permission")
                        )
                    }
                }
            }

            // Appearance & Display Preferences
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Companion Preferences",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Dark Mode Shell")
                        Switch(
                            checked = isDarkTheme,
                            onCheckedChange = { scope.launch { repository.setDarkTheme(it) } },
                            modifier = Modifier.testTag("switch_dark_theme")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Keep Screen On")
                            Text("Prevent sleep while interacting with Sae", style = MaterialTheme.typography.bodySmall)
                        }
                        Switch(
                            checked = keepScreenOn,
                            onCheckedChange = { scope.launch { repository.setKeepScreenOn(it) } },
                            modifier = Modifier.testTag("switch_keep_screen_on")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Pause STT During Audio")
                            Text(
                                "Mute mic recognition when Sae plays speaker audio (bypassed with headphones)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = pauseSttDuringPlayback,
                            onCheckedChange = { scope.launch { repository.setPauseSttDuringPlayback(it) } },
                            modifier = Modifier.testTag("switch_pause_stt_audio")
                        )
                    }
                }
            }

            // Floating Overlay Controls & Behavior
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            "Floating Companion Overlay",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = if (isOverlayRunning) "Active" else "Stopped",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = if (isOverlayRunning) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.7f)
                            }
                        )
                    }

                    Text(
                        "Starts only when $serverIp:$serverPort is open and Sae is running. Closes automatically when you enter the main app.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("Overlay Opacity", fontWeight = FontWeight.Medium)
                            Text(
                                "${(overlayOpacity * 100).roundToInt()}%",
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        Slider(
                            value = overlayOpacity,
                            onValueChange = { value ->
                                scope.launch { repository.setOverlayOpacity(value) }
                            },
                            valueRange = 0.35f..1.0f,
                            modifier = Modifier.testTag("overlay_opacity_slider")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Lock Position (Pass-Through)", fontWeight = FontWeight.Medium)
                            Text(
                                "Taps go through Sae to apps behind her. Unlock here or from notification.",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = overlayPassThrough,
                            onCheckedChange = { scope.launch { repository.setOverlayPassThrough(it) } },
                            modifier = Modifier.testTag("switch_overlay_pass_through")
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Auto-Launch When Minimized", fontWeight = FontWeight.Medium)
                            Text(
                                "Start floating overlay on minimize (only if Sae is running)",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Switch(
                            checked = autoOverlayOnMinimize,
                            onCheckedChange = { scope.launch { repository.setAutoOverlayOnMinimize(it) } },
                            modifier = Modifier.testTag("switch_auto_overlay")
                        )
                    }

                    Spacer(modifier = Modifier.height(2.dp))

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("launch_overlay_button"),
                            onClick = {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotificationPermission) {
                                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                }
                                if (!Settings.canDrawOverlays(context)) {
                                    val intent = Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:${context.packageName}")
                                    )
                                    context.startActivity(intent)
                                } else {
                                    scope.launch {
                                        val portNum = serverPort.toIntOrNull()
                                        val reachable = portNum != null &&
                                            EndpointChecker.isEndpointReachable(serverIp, portNum, serverPath).isReachable
                                        if (!reachable) {
                                            Toast.makeText(
                                                context,
                                                "Cannot launch overlay: port $serverIp:$serverPort is closed or Sae is not running.",
                                                Toast.LENGTH_LONG
                                            ).show()
                                            return@launch
                                        }
                                        val serviceIntent = Intent(context, FloatingWaifuService::class.java)
                                        ContextCompat.startForegroundService(context, serviceIntent)
                                    }
                                }
                            }
                        ) {
                            Text(if (isOverlayRunning) "Restart Overlay" else "Launch Overlay")
                        }
                        Button(
                            enabled = isOverlayRunning,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("stop_overlay_button"),
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                            onClick = {
                                val serviceIntent = Intent(context, FloatingWaifuService::class.java)
                                context.stopService(serviceIntent)
                            }
                        ) {
                            Text("Stop Overlay")
                        }
                    }
                }
            }
        }
    }
}