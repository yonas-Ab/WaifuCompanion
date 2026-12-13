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
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.NetworkCheck
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import com.sae.network.SaeCoreClient
import com.sae.network.SaeCoreConfig
import com.sae.network.SaeCoreConnectionState
import com.sae.network.SaeCoreHealthResult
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
    saeCoreClient: SaeCoreClient,
    currentWebView: WebView?,
    onReloadRequested: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val currentIp by repository.serverIpFlow.collectAsState(initial = "127.0.0.1")
    val currentPort by repository.serverPortFlow.collectAsState(initial = "8000")
    val currentCoreHost by repository.saeCoreHostFlow.collectAsState(initial = SaeCoreConfig.DEFAULT_HOST)
    val currentCorePort by repository.saeCorePortFlow.collectAsState(initial = SaeCoreConfig.DEFAULT_PORT.toString())
    val currentCoreTls by repository.saeCoreUseTlsFlow.collectAsState(initial = false)
    val customPresets by repository.customPresetsFlow.collectAsState(initial = emptyList())
    val saeCoreState by saeCoreClient.connectionState.collectAsState()

    var ipInput by remember { mutableStateOf(currentIp) }
    var portInput by remember { mutableStateOf(currentPort) }
    var coreHostInput by remember { mutableStateOf(currentCoreHost) }
    var corePortInput by remember { mutableStateOf(currentCorePort) }
    var coreTlsInput by remember { mutableStateOf(currentCoreTls) }
    var status by remember { mutableStateOf<ConnectionStatus>(ConnectionStatus.Idle) }
    var coreHealth by remember { mutableStateOf<SaeCoreHealthResult?>(null) }
    var checkingCore by remember { mutableStateOf(false) }
    var showAddPresetDialog by remember { mutableStateOf(false) }
    var newPresetName by remember { mutableStateOf("") }

    fun runConnectionCheck(ip: String, port: String) {
        scope.launch {
            status = ConnectionStatus.Checking
            val portNum = port.trim().toIntOrNull()
            if (portNum == null) {
                status = ConnectionStatus.Offline("Invalid port")
                return@launch
            }
            val result = SaeCoreClient.isEndpointReachable(ip.trim(), portNum)
            status = if (result.isReachable) {
                ConnectionStatus.Online(result.statusDetail, result.latencyMs)
            } else {
                ConnectionStatus.Offline(result.statusDetail)
            }
        }
    }

    fun runCoreHealthCheck(host: String, port: String, useTls: Boolean) {
        scope.launch {
            checkingCore = true
            val portNum = port.trim().toIntOrNull() ?: SaeCoreConfig.DEFAULT_PORT
            coreHealth = saeCoreClient.checkHealth(
                SaeCoreConfig(host = host.trim(), port = portNum, useTls = useTls)
            )
            checkingCore = false
        }
    }

    LaunchedEffect(currentIp, currentPort) {
        ipInput = currentIp
        portInput = currentPort
        runConnectionCheck(currentIp, currentPort)
    }

    LaunchedEffect(currentCoreHost, currentCorePort, currentCoreTls) {
        coreHostInput = currentCoreHost
        corePortInput = currentCorePort
        coreTlsInput = currentCoreTls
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
                                        "http://${ipInput.trim()}:${portInput.trim()}",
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
                                    imageVector = Icons.Default.ErrorOutline,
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
                                    imageVector = Icons.Default.NetworkCheck,
                                    contentDescription = "Connection check ready",
                                    modifier = Modifier.size(26.dp)
                                )
                                Text("Ready to test", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }

                    IconButton(
                        onClick = { runConnectionCheck(ipInput, portInput) },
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

            // Frontend WebView IP & Port Card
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
                                    repository.saveServerSettings(ipInput, portInput)
                                    onReloadRequested()
                                    runConnectionCheck(ipInput, portInput)
                                    Toast.makeText(
                                        context,
                                        "Saved & Reloading: http://${ipInput.trim()}:${portInput.trim()}",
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

            // SaeCore Backend (Port 9696 HTTP + WebSocket) Card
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Hub,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSecondaryContainer
                            )
                            Text(
                                text = "SaeCore Backend",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        val stateLabel = when (val st = saeCoreState) {
                            is SaeCoreConnectionState.Connected -> "Connected"
                            is SaeCoreConnectionState.Connecting -> "Connecting..."
                            is SaeCoreConnectionState.Reconnecting -> "Retry #${st.attempt}"
                            is SaeCoreConnectionState.Error -> "Error"
                            SaeCoreConnectionState.Disconnected -> "Disconnected"
                        }
                        Text(
                            text = stateLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold
                        )
                    }

                    Text(
                        text = "WebSocket endpoint: ${if (coreTlsInput) "wss" else "ws"}://${coreHostInput.trim()}:${corePortInput.trim()}/ws/session",
                        style = MaterialTheme.typography.bodySmall
                    )

                    coreHealth?.let { health ->
                        Text(
                            text = if (health.isReachable) {
                                "Health check: ${health.statusDetail} (${health.latencyMs}ms)"
                            } else {
                                "Health check failed: ${health.statusDetail}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = if (health.isReachable) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.error
                            }
                        )
                    }

                    OutlinedTextField(
                        value = coreHostInput,
                        onValueChange = { coreHostInput = it },
                        label = { Text("SaeCore Host (e.g. 127.0.0.1 or LAN IP)") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("saecore_host_input")
                    )

                    OutlinedTextField(
                        value = corePortInput,
                        onValueChange = { corePortInput = it },
                        label = { Text("SaeCore Port (default 9696)") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("saecore_port_input")
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Use Secure WebSocket (WSS/HTTPS)")
                        Switch(
                            checked = coreTlsInput,
                            onCheckedChange = { coreTlsInput = it }
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            enabled = !checkingCore,
                            onClick = { runCoreHealthCheck(coreHostInput, corePortInput, coreTlsInput) },
                            modifier = Modifier
                                .height(48.dp)
                                .testTag("test_saecore_health_button")
                        ) {
                            Text(if (checkingCore) "Checking..." else "Test Health")
                        }

                        Button(
                            onClick = {
                                val parsedPort = corePortInput.trim().toIntOrNull() ?: SaeCoreConfig.DEFAULT_PORT
                                scope.launch {
                                    repository.saveSaeCoreSettings(coreHostInput, parsedPort.toString(), coreTlsInput)
                                    saeCoreClient.connect(
                                        SaeCoreConfig(
                                            host = coreHostInput.trim(),
                                            port = parsedPort,
                                            useTls = coreTlsInput
                                        )
                                    )
                                }
                            },
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .testTag("connect_saecore_button")
                        ) {
                            Text("Save & Connect")
                        }
                    }

                    if (saeCoreState !is SaeCoreConnectionState.Disconnected) {
                        OutlinedButton(
                            onClick = { saeCoreClient.disconnect() },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("disconnect_saecore_button")
                        ) {
                            Text("Disconnect SaeCore")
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
                            imageVector = Icons.Default.Dns,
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
                            val isSelected = ipInput.trim() == preset.ip && portInput.trim() == preset.port
                            AssistChip(
                                onClick = {
                                    ipInput = preset.ip
                                    portInput = preset.port
                                    scope.launch {
                                        repository.saveServerSettings(preset.ip, preset.port)
                                        onReloadRequested()
                                        runConnectionCheck(preset.ip, preset.port)
                                    }
                                },
                                label = {
                                    Text(
                                        "${preset.name} (${preset.ip}:${preset.port})",
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                modifier = Modifier.testTag("preset_${preset.id}")
                            )
                        }

                        customPresets.forEach { preset ->
                            val isSelected = ipInput.trim() == preset.ip && portInput.trim() == preset.port
                            InputChip(
                                selected = isSelected,
                                onClick = {
                                    ipInput = preset.ip
                                    portInput = preset.port
                                    scope.launch {
                                        repository.saveServerSettings(preset.ip, preset.port)
                                        onReloadRequested()
                                        runConnectionCheck(preset.ip, preset.port)
                                    }
                                },
                                label = { Text("${preset.name} (${preset.ip}:${preset.port})") },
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
                        "Save ${ipInput.trim()}:${portInput.trim()} for quick switching:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = newPresetName,
                        onValueChange = { newPresetName = it },
                        label = { Text("Preset Name (e.g. Home PC)") },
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
                            repository.addCustomPreset(label, ipInput, portInput)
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