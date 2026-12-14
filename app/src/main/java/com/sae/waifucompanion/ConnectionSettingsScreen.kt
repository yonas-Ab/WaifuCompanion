package com.sae.waifucompanion

import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.sae.network.EndpointChecker
import kotlinx.coroutines.launch

sealed class ConnectionStatus {
    data object Idle : ConnectionStatus()
    data object Checking : ConnectionStatus()
    data class Online(val detail: String, val latencyMs: Long) : ConnectionStatus()
    data class Offline(val reason: String) : ConnectionStatus()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ConnectionSettingsScreen(
    repository: SettingsRepository,
    currentWebView: WebView?,
    onReloadRequested: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentIp by repository.serverIpFlow.collectAsState(initial = "127.0.0.1")
    val currentPort by repository.serverPortFlow.collectAsState(initial = "8000")
    val currentPath by repository.serverPathFlow.collectAsState(initial = "")
    val customPresets by repository.customPresetsFlow.collectAsState(initial = emptyList())

    var ipInput by remember { mutableStateOf(currentIp) }
    var portInput by remember { mutableStateOf(currentPort) }
    var pathInput by remember { mutableStateOf(currentPath) }
    var status by remember { mutableStateOf<ConnectionStatus>(ConnectionStatus.Idle) }
    var showAddPresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }

    fun runConnectionCheck(ip: String, port: String, path: String) {
        scope.launch {
            status = ConnectionStatus.Checking
            val portNum = port.trim().toIntOrNull()
            if (portNum == null) {
                status = ConnectionStatus.Offline("Invalid port")
                return@launch
            }
            val result = EndpointChecker.isEndpointReachable(
                host = ip.trim(),
                port = portNum,
                path = SettingsRepository.normalizeServerPath(path)
            )
            status = if (result.isReachable) {
                ConnectionStatus.Online(result.statusDetail, result.latencyMs)
            } else {
                ConnectionStatus.Offline(result.statusDetail)
            }
        }
    }

    LaunchedEffect(currentIp, currentPort, currentPath) {
        ipInput = currentIp
        portInput = currentPort
        pathInput = currentPath
        runConnectionCheck(currentIp, currentPort, currentPath)
    }

    val previewUrl = SettingsRepository.buildFrontendUrl(ipInput, portInput, pathInput)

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
                text = "Connection Configurations",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            // Live Frontend Reachability Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        when (val current = status) {
                            is ConnectionStatus.Checking -> {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(24.dp),
                                    strokeWidth = 2.5.dp
                                )
                                Column {
                                    Text("Checking Frontend...", fontWeight = FontWeight.SemiBold)
                                    Text(
                                        previewUrl,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            is ConnectionStatus.Online -> {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Server online",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp)
                                )
                                Column {
                                    Text(
                                        "Frontend Online (${current.latencyMs}ms)",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        current.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            is ConnectionStatus.Offline -> {
                                Icon(
                                    imageVector = AppIcons.ErrorOutline,
                                    contentDescription = "Server offline",
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(26.dp)
                                )
                                Column {
                                    Text(
                                        "Frontend Unreachable",
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                    Text(
                                        current.reason,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            ConnectionStatus.Idle -> {
                                Icon(
                                    imageVector = AppIcons.NetworkCheck,
                                    contentDescription = "Connection check ready",
                                    modifier = Modifier.size(26.dp)
                                )
                                Text("Ready to test", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    IconButton(
                        onClick = { runConnectionCheck(ipInput, portInput, pathInput) },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("test_connection_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Test frontend connection"
                        )
                    }
                }
            }

            // Frontend WebView IP, Port & Optional Path Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Companion Web Frontend",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )

                    OutlinedTextField(
                        value = ipInput,
                        onValueChange = { ipInput = it },
                        label = { Text("Server IP Address / Host") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_ip_input")
                    )

                    OutlinedTextField(
                        value = portInput,
                        onValueChange = { portInput = it },
                        label = { Text("Frontend Port") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_port_input")
                    )

                    OutlinedTextField(
                        value = pathInput,
                        onValueChange = { pathInput = it },
                        label = { Text("Optional Path (e.g. /debug.html)") },
                        placeholder = { Text("Leave empty for default root") },
                        singleLine = true,
                        trailingIcon = {
                            if (pathInput.isNotBlank()) {
                                IconButton(onClick = { pathInput = "" }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Clear optional path"
                                    )
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("server_path_input")
                    )

                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        val normalized = SettingsRepository.normalizeServerPath(pathInput)
                        FilterChip(
                            selected = normalized.isEmpty(),
                            onClick = { pathInput = "" },
                            label = { Text("Default (/)") },
                            modifier = Modifier.testTag("path_chip_default")
                        )
                        FilterChip(
                            selected = normalized == "/debug.html",
                            onClick = { pathInput = "/debug.html" },
                            label = { Text("/debug.html") },
                            modifier = Modifier.testTag("path_chip_debug")
                        )
                        FilterChip(
                            selected = normalized == "/index.html",
                            onClick = { pathInput = "/index.html" },
                            label = { Text("/index.html") },
                            modifier = Modifier.testTag("path_chip_index")
                        )
                    }

                    Text(
                        text = "Target URL: $previewUrl",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = {
                                newPresetName = ""
                                showAddPresetDialog = true
                            },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("save_preset_button")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Save Preset")
                        }

                        Button(
                            onClick = {
                                scope.launch {
                                    repository.saveServerSettings(ipInput, portInput, pathInput)
                                    onReloadRequested()
                                    runConnectionCheck(ipInput, portInput, pathInput)
                                    Toast.makeText(
                                        context,
                                        "Saved & Reloading: $previewUrl",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("save_reload_button")
                        ) {
                            Text("Save & Reload")
                        }
                    }
                }
            }

            // Quick Presets Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = AppIcons.Dns,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "Quick Frontend Presets",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        SettingsRepository.BUILT_IN_PRESETS.forEach { preset ->
                            val isSelected = ipInput.trim() == preset.ip &&
                                portInput.trim() == preset.port &&
                                SettingsRepository.normalizeServerPath(pathInput) == preset.path
                            AssistChip(
                                onClick = {
                                    ipInput = preset.ip
                                    portInput = preset.port
                                    pathInput = preset.path
                                    scope.launch {
                                        repository.saveServerSettings(preset.ip, preset.port, preset.path)
                                        onReloadRequested()
                                        runConnectionCheck(preset.ip, preset.port, preset.path)
                                    }
                                },
                                label = {
                                    Text(
                                        "${preset.name} (${preset.ip}:${preset.port}${preset.path})",
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.testTag("preset_${preset.id}")
                            )
                        }

                        customPresets.forEach { preset ->
                            val isSelected = ipInput.trim() == preset.ip &&
                                portInput.trim() == preset.port &&
                                SettingsRepository.normalizeServerPath(pathInput) == preset.path
                            InputChip(
                                selected = isSelected,
                                onClick = {
                                    ipInput = preset.ip
                                    portInput = preset.port
                                    pathInput = preset.path
                                    scope.launch {
                                        repository.saveServerSettings(preset.ip, preset.port, preset.path)
                                        onReloadRequested()
                                        runConnectionCheck(preset.ip, preset.port, preset.path)
                                    }
                                },
                                label = { Text("${preset.name} (${preset.ip}:${preset.port}${preset.path})") },
                                trailingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Delete preset ${preset.name}",
                                        modifier = Modifier
                                            .size(18.dp)
                                            .clickable {
                                                scope.launch { repository.removeCustomPreset(preset.id) }
                                            }
                                    )
                                },
                                modifier = Modifier.testTag("custom_preset_${preset.id}")
                            )
                        }
                    }
                }
            }

            // Data Management Card
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Data Management",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Button(
                        colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                        onClick = {
                            currentWebView?.let { webView ->
                                webView.clearCache(true)
                                webView.clearHistory()
                                webView.clearFormData()
                            }
                            WebStorage.getInstance().deleteAllData()
                            CookieManager.getInstance().removeAllCookies(null)
                            CookieManager.getInstance().flush()
                            Toast.makeText(context, "Cache, Cookies, and History cleared", Toast.LENGTH_SHORT).show()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("clear_cache_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Clear Cache, Cookies, & Storage")
                    }
                }
            }
        }
    }

    if (showAddPresetDialog) {
        AlertDialog(
            onDismissRequest = { showAddPresetDialog = false },
            title = { Text("Save Server Preset") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Save $previewUrl for quick switching:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = newPresetName,
                        onValueChange = { newPresetName = it },
                        label = { Text("Preset Name (e.g. Debug Mode)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("preset_name_input")
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val label = newPresetName.trim().ifEmpty { ipInput.trim() }
                        scope.launch {
                            repository.addCustomPreset(label, ipInput, portInput, pathInput)
                            showAddPresetDialog = false
                            Toast.makeText(context, "Preset saved", Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddPresetDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}