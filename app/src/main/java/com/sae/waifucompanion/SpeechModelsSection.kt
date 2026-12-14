package com.sae.waifucompanion

import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import com.sae.speech.controller.SpeechController
import com.sae.speech.models.ModelManager
import kotlinx.coroutines.launch

@Composable
fun SpeechModelsSection(
    speechController: SpeechController,
    repository: SettingsRepository
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val modelState by speechController.modelManager.state.collectAsState()
    val selectedEngineId by speechController.selectedEngineId.collectAsState()
    val factories = remember { speechController.registry.getAll() }
    val activeFactory = remember(selectedEngineId) {
        speechController.registry.getById(selectedEngineId) ?: speechController.registry.defaultFactory()
    }
    val modelTargetFactory = remember(activeFactory, factories) {
        if (activeFactory.capabilities.requiresLocalModel) {
            activeFactory
        } else {
            factories.firstOrNull { it.capabilities.requiresLocalModel } ?: activeFactory
        }
    }

    var showDownloadDialog by remember { mutableStateOf(false) }
    var downloadName by remember { mutableStateOf("") }
    var downloadUrl by remember { mutableStateOf("") }

    val directoryPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            } catch (_: Exception) {
            }
            scope.launch {
                val res = speechController.modelManager.importFromDirectoryUri(
                    treeUri = uri,
                    capabilities = modelTargetFactory.capabilities
                )
                Toast.makeText(
                    context,
                    res.fold(
                        onSuccess = { "Imported ${it.name}" },
                        onFailure = { it.message ?: "Import failed" }
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val zipPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                val res = speechController.modelManager.importFromZipUri(
                    zipUri = uri,
                    capabilities = modelTargetFactory.capabilities
                )
                Toast.makeText(
                    context,
                    res.fold(
                        onSuccess = { "Imported ${it.name}" },
                        onFailure = { it.message ?: "Archive import failed" }
                    ),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Native Speech Engine & Models",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    text = ModelManager.formatBytes(modelState.totalStorageBytes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.Bold
                )
            }

            // Engine adapter selector
            factories.forEach { factory ->
                val isSelected = factory.engineId == selectedEngineId
                Surface(
                    onClick = {
                        speechController.selectEngine(factory.engineId)
                        scope.launch { repository.setSelectedSpeechEngine(factory.engineId) }
                    },
                    shape = MaterialTheme.shapes.medium,
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = {
                                speechController.selectEngine(factory.engineId)
                                scope.launch { repository.setSelectedSpeechEngine(factory.engineId) }
                            }
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(factory.capabilities.displayName, fontWeight = FontWeight.SemiBold)
                            Text(
                                text = "${factory.runtimeStatusSummary()} • ${factory.capabilities.sampleRateHz} Hz • ${factory.capabilities.supportedLanguages.joinToString()}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (factory.capabilities.requiredFiles.isNotEmpty()) {
                                Text(
                                    text = "Required: ${factory.capabilities.requiredFiles.joinToString(", ")}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            if (modelState.isBusy) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    val pct = modelState.downloadProgressPercent
                    if (pct != null) {
                        LinearProgressIndicator(
                            progress = { pct / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    modelState.lastStatusMessage?.let { msg ->
                        Text(msg, style = MaterialTheme.typography.bodySmall)
                    }
                }
            } else {
                modelState.lastStatusMessage?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // SAF & Download actions
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    enabled = !modelState.isBusy,
                    onClick = { directoryPicker.launch(null) },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("import_model_folder_button")
                ) {
                    Icon(AppIcons.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import Folder")
                }

                OutlinedButton(
                    enabled = !modelState.isBusy,
                    onClick = {
                        zipPicker.launch(
                            arrayOf(
                                "application/zip",
                                "application/x-zip-compressed",
                                "application/x-zip",
                                "application/octet-stream"
                            )
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("import_model_zip_button")
                ) {
                    Icon(AppIcons.UploadFile, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Import ZIP")
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = !modelState.isBusy,
                    onClick = { showDownloadDialog = true },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("download_model_button")
                ) {
                    Icon(AppIcons.CloudDownload, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Download Model")
                }

                OutlinedButton(
                    onClick = {
                        speechController.releaseEngine()
                        Toast.makeText(context, "Released STT engine from RAM", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .height(48.dp)
                        .testTag("release_stt_memory_button")
                ) {
                    Icon(AppIcons.Memory, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Free RAM")
                }
            }

            HorizontalDivider()

            Text(
                text = "Installed Models (${modelState.models.size})",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            if (modelState.models.isEmpty()) {
                Text(
                    text = "No models installed in private storage yet. Import a Sherpa-ONNX Zipformer folder/ZIP or download from a configurable URL.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                modelState.models.forEach { model ->
                    val isActive = model.id == modelState.activeModelId
                    Surface(
                        onClick = {
                            val res = speechController.modelManager.selectActiveModel(model.id)
                            res.onFailure {
                                Toast.makeText(context, it.message ?: "Cannot activate", Toast.LENGTH_SHORT).show()
                            }
                        },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(
                                    imageVector = if (isActive) {
                                        Icons.Default.CheckCircle
                                    } else {
                                        AppIcons.RadioButtonUnchecked
                                    },
                                    contentDescription = if (isActive) "Active model" else "Inactive model",
                                    tint = if (isActive) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    }
                                )
                                Column {
                                    Text(model.name, fontWeight = FontWeight.Medium)
                                    Text(
                                        text = "${ModelManager.formatBytes(model.sizeBytes)} • ${model.sourceLabel}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = { speechController.modelManager.deleteModel(model.id) },
                                modifier = Modifier.size(48.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Delete,
                                    contentDescription = "Delete model ${model.name}",
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showDownloadDialog) {
        AlertDialog(
            onDismissRequest = { showDownloadDialog = false },
            title = { Text("Download Speech Model (.zip)") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Enter a ZIP archive URL containing ${modelTargetFactory.capabilities.requiredFiles.joinToString(", ")}. If validation fails, your existing active model stays untouched.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedTextField(
                        value = downloadName,
                        onValueChange = { downloadName = it },
                        label = { Text("Model Name (e.g. Zipformer EN)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = downloadUrl,
                        onValueChange = { downloadUrl = it },
                        label = { Text("ZIP Download URL (https://...)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = downloadName.trim()
                        val url = downloadUrl.trim()
                        showDownloadDialog = false
                        scope.launch {
                            val res = speechController.modelManager.downloadZipFromUrl(
                                modelName = name,
                                zipUrl = url,
                                capabilities = modelTargetFactory.capabilities
                            )
                            Toast.makeText(
                                context,
                                res.fold(
                                    onSuccess = { "Downloaded ${it.name}" },
                                    onFailure = { it.message ?: "Download failed" }
                                ),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                ) {
                    Text("Download")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDownloadDialog = false }) {
                    Text("Cancel")
                }
            }
        )
    }
}
