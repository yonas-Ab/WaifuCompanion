package com.sae.speech.models

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.sae.speech.api.EngineCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.ZipInputStream

data class InstalledSpeechModel(
    val id: String,
    val name: String,
    val engineId: String,
    val directoryPath: String,
    val sizeBytes: Long,
    val sourceLabel: String,
    val installedAtMs: Long,
    val isValid: Boolean
)

data class ModelManagerState(
    val models: List<InstalledSpeechModel> = emptyList(),
    val activeModelId: String? = null,
    val totalStorageBytes: Long = 0L,
    val isBusy: Boolean = false,
    val downloadProgressPercent: Int? = null,
    val lastStatusMessage: String? = null
)

/**
 * Manages STT models in app private storage (`filesDir/stt_models`).
 * Supports SAF directory imports, ZIP package imports, configurable URL downloads,
 * strict validation before activation, storage accounting, and preserving the working model
 * if a new import or download fails validation.
 */
class ModelManager(private val context: Context) {

    private val modelsRoot = File(context.filesDir, "stt_models").apply { mkdirs() }
    private val indexFile = File(modelsRoot, "models_index.json")

    private val _state = MutableStateFlow(loadStateFromDisk())
    val state: StateFlow<ModelManagerState> = _state.asStateFlow()

    fun getActiveModel(engineId: String? = null): InstalledSpeechModel? {
        val current = _state.value
        val active = current.models.firstOrNull { it.id == current.activeModelId && it.isValid }
        if (active != null && (engineId == null || active.engineId == engineId)) {
            return active
        }
        return current.models.firstOrNull { it.isValid && (engineId == null || it.engineId == engineId) }
    }

    suspend fun importFromDirectoryUri(
        treeUri: Uri,
        capabilities: EngineCapabilities,
        displayName: String? = null
    ): Result<InstalledSpeechModel> = withContext(Dispatchers.IO) {
        setBusy(true, "Inspecting selected model directory...")
        val stagingDir = createStagingDir()
        try {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: return@withContext failAndClean(stagingDir, "Unable to open selected folder.")

            val copiedCount = copyDocumentFiles(rootDoc, stagingDir)
            if (copiedCount == 0) {
                return@withContext failAndClean(stagingDir, "Selected directory contains no readable files.")
            }

            val modelName = displayName?.takeIf { it.isNotBlank() }
                ?: rootDoc.name?.takeIf { it.isNotBlank() }
                ?: "Imported Model"

            commitValidatedStaging(
                stagingDir = stagingDir,
                modelName = modelName,
                sourceLabel = "SAF Directory",
                capabilities = capabilities
            )
        } catch (ex: Exception) {
            failAndClean(stagingDir, ex.localizedMessage ?: "Model directory import failed.")
        } finally {
            setBusy(false, null)
        }
    }

    suspend fun importFromZipUri(
        zipUri: Uri,
        capabilities: EngineCapabilities,
        displayName: String? = null
    ): Result<InstalledSpeechModel> = withContext(Dispatchers.IO) {
        setBusy(true, "Extracting model package...")
        val stagingDir = createStagingDir()
        try {
            val doc = DocumentFile.fromSingleUri(context, zipUri)
            val resolvedName = displayName?.takeIf { it.isNotBlank() }
                ?: doc?.name?.removeSuffix(".zip")?.takeIf { it.isNotBlank() }
                ?: "Imported Package"

            context.contentResolver.openInputStream(zipUri)?.use { input ->
                unzipSafely(BufferedInputStream(input), stagingDir)
            } ?: return@withContext failAndClean(stagingDir, "Unable to read selected archive.")

            flattenSingleSubdirectoryIfNeeded(stagingDir)

            commitValidatedStaging(
                stagingDir = stagingDir,
                modelName = resolvedName,
                sourceLabel = "SAF Archive",
                capabilities = capabilities
            )
        } catch (ex: Exception) {
            failAndClean(stagingDir, ex.localizedMessage ?: "ZIP import failed.")
        } finally {
            setBusy(false, null)
        }
    }

    suspend fun downloadZipFromUrl(
        modelName: String,
        zipUrl: String,
        capabilities: EngineCapabilities
    ): Result<InstalledSpeechModel> = withContext(Dispatchers.IO) {
        val cleanUrl = zipUrl.trim().trim('"', '\'', '`', ' ')
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return@withContext Result.failure(IllegalArgumentException("Enter a valid http:// or https:// model URL."))
        }
        setBusy(true, "Downloading model package...")
        val stagingDir = createStagingDir()
        val archiveFile = File(stagingDir.parentFile, "download_${System.currentTimeMillis()}.zip")
        try {
            val connection = (URL(cleanUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
            }
            val code = connection.responseCode
            if (code !in 200..299) {
                connection.disconnect()
                return@withContext failAndClean(stagingDir, "Download failed with HTTP $code.")
            }

            val totalBytes = connection.contentLengthLong
            var downloaded = 0L
            connection.inputStream.use { input ->
                FileOutputStream(archiveFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        if (totalBytes > 0) {
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                            _state.value = _state.value.copy(downloadProgressPercent = pct)
                        }
                    }
                }
            }
            connection.disconnect()

            archiveFile.inputStream().use { input ->
                unzipSafely(BufferedInputStream(input), stagingDir)
            }
            flattenSingleSubdirectoryIfNeeded(stagingDir)

            val resolvedName = modelName.trim().ifEmpty {
                cleanUrl.substringAfterLast('/').substringBefore('?').removeSuffix(".zip")
                    .ifBlank { "Downloaded Model" }
            }

            commitValidatedStaging(
                stagingDir = stagingDir,
                modelName = resolvedName,
                sourceLabel = "URL Download",
                capabilities = capabilities
            )
        } catch (ex: Exception) {
            failAndClean(stagingDir, ex.localizedMessage ?: "Download failed.")
        } finally {
            archiveFile.delete()
            _state.value = _state.value.copy(downloadProgressPercent = null)
            setBusy(false, null)
        }
    }

    fun selectActiveModel(modelId: String): Result<Unit> {
        val current = _state.value
        val target = current.models.firstOrNull { it.id == modelId }
            ?: return Result.failure(IllegalArgumentException("Model not found."))
        if (!target.isValid || !File(target.directoryPath).exists()) {
            return Result.failure(IllegalStateException("Model files are missing or invalid."))
        }
        val updated = current.copy(
            activeModelId = target.id,
            lastStatusMessage = "Activated ${target.name}"
        )
        persistAndEmit(updated)
        return Result.success(Unit)
    }

    fun deleteModel(modelId: String) {
        val current = _state.value
        val target = current.models.firstOrNull { it.id == modelId } ?: return
        File(target.directoryPath).deleteRecursively()
        val remaining = current.models.filterNot { it.id == modelId }
        val nextActive = if (current.activeModelId == modelId) {
            remaining.firstOrNull { it.isValid }?.id
        } else {
            current.activeModelId
        }
        val updated = current.copy(
            models = remaining,
            activeModelId = nextActive,
            totalStorageBytes = remaining.sumOf { it.sizeBytes },
            lastStatusMessage = "Removed ${target.name}"
        )
        persistAndEmit(updated)
    }

    fun clearStatusMessage() {
        _state.value = _state.value.copy(lastStatusMessage = null)
    }

    private fun commitValidatedStaging(
        stagingDir: File,
        modelName: String,
        sourceLabel: String,
        capabilities: EngineCapabilities
    ): Result<InstalledSpeechModel> {
        val missing = validateRequiredFiles(stagingDir, capabilities.requiredFiles)
        if (missing.isNotEmpty()) {
            return failAndClean(
                stagingDir,
                "Validation failed. Missing required files for ${capabilities.displayName}: ${missing.joinToString(", ")}. Existing active model preserved."
            )
        }

        val modelId = "model_${System.currentTimeMillis()}"
        val engineDir = File(modelsRoot, capabilities.engineId).apply { mkdirs() }
        val targetDir = File(engineDir, modelId)
        if (!stagingDir.renameTo(targetDir)) {
            stagingDir.copyRecursively(targetDir, overwrite = true)
            stagingDir.deleteRecursively()
        }

        val sizeBytes = calculateDirectorySize(targetDir)
        val installed = InstalledSpeechModel(
            id = modelId,
            name = modelName,
            engineId = capabilities.engineId,
            directoryPath = targetDir.absolutePath,
            sizeBytes = sizeBytes,
            sourceLabel = sourceLabel,
            installedAtMs = System.currentTimeMillis(),
            isValid = true
        )

        val current = _state.value
        val updatedList = listOf(installed) + current.models
        val nextActive = current.activeModelId ?: installed.id
        val updatedState = current.copy(
            models = updatedList,
            activeModelId = nextActive,
            totalStorageBytes = updatedList.sumOf { it.sizeBytes },
            lastStatusMessage = "Installed ${installed.name} (${formatBytes(sizeBytes)})"
        )
        persistAndEmit(updatedState)
        return Result.success(installed)
    }

    private fun validateRequiredFiles(dir: File, patterns: List<String>): List<String> {
        val files = dir.listFiles()?.filter { it.isFile && it.length() > 0L }.orEmpty()
        return patterns.filter { pattern ->
            files.none { file -> matchesWildcard(file.name, pattern) }
        }
    }

    private fun matchesWildcard(fileName: String, pattern: String): Boolean {
        val regexPattern = buildString {
            append("^")
            pattern.split("*").forEachIndexed { index, part ->
                if (index > 0) append(".*")
                if (part.isNotEmpty()) append(Regex.escape(part))
            }
            append("$")
        }
        return Regex(regexPattern, RegexOption.IGNORE_CASE).matches(fileName)
    }

    private fun copyDocumentFiles(folder: DocumentFile, targetDir: File, depth: Int = 0): Int {
        var count = 0
        for (entry in folder.listFiles()) {
            val entryName = entry.name ?: continue
            if (entryName == "__MACOSX") continue
            if (entry.isFile) {
                val safeName = sanitizeFilename(entryName)
                val dest = File(targetDir, safeName)
                context.contentResolver.openInputStream(entry.uri)?.use { input ->
                    FileOutputStream(dest).use { output ->
                        input.copyTo(output)
                    }
                    count++
                }
            } else if (entry.isDirectory && depth < 2) {
                count += copyDocumentFiles(entry, targetDir, depth + 1)
            }
        }
        return count
    }

    private fun unzipSafely(input: BufferedInputStream, targetDir: File) {
        val canonicalRoot = targetDir.canonicalPath
        ZipInputStream(input).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                val outFile = File(targetDir, entry.name)
                val canonicalOut = outFile.canonicalPath
                if (!canonicalOut.startsWith(canonicalRoot + File.separator) && canonicalOut != canonicalRoot) {
                    throw SecurityException("Blocked unsafe archive path: ${entry.name}")
                }
                if (entry.isDirectory) {
                    outFile.mkdirs()
                } else {
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { output ->
                        zip.copyTo(output)
                    }
                }
                zip.closeEntry()
            }
        }
    }

    private fun flattenSingleSubdirectoryIfNeeded(stagingDir: File) {
        File(stagingDir, "__MACOSX").takeIf { it.exists() }?.deleteRecursively()
        repeat(3) {
            val entries = stagingDir.listFiles()
                ?.filter { it.name != "__MACOSX" }
                .orEmpty()
            if (entries.size == 1 && entries[0].isDirectory) {
                val nested = entries[0]
                nested.listFiles()?.forEach { child ->
                    val target = File(stagingDir, child.name)
                    if (!child.renameTo(target)) {
                        child.copyRecursively(target, overwrite = true)
                    }
                }
                nested.deleteRecursively()
            } else {
                return
            }
        }
    }

    private fun sanitizeFilename(name: String): String {
        return name.replace("/", "_").replace("\\", "_").replace("..", "_")
    }

    private fun createStagingDir(): File {
        return File(modelsRoot, "staging_${System.currentTimeMillis()}").apply { mkdirs() }
    }

    private fun failAndClean(stagingDir: File, message: String): Result<InstalledSpeechModel> {
        stagingDir.deleteRecursively()
        _state.value = _state.value.copy(lastStatusMessage = message)
        return Result.failure(IllegalStateException(message))
    }

    private fun setBusy(busy: Boolean, status: String?) {
        _state.value = _state.value.copy(
            isBusy = busy,
            lastStatusMessage = status ?: _state.value.lastStatusMessage
        )
    }

    private fun calculateDirectorySize(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    private fun loadStateFromDisk(): ModelManagerState {
        if (!indexFile.exists()) {
            return ModelManagerState()
        }
        return try {
            val root = JSONObject(indexFile.readText())
            val activeId = root.optString("activeModelId", "").ifBlank { null }
            val arr = root.optJSONArray("models") ?: JSONArray()
            val list = buildList {
                for (i in 0 until arr.length()) {
                    val item = arr.getJSONObject(i)
                    val path = item.getString("directoryPath")
                    val dir = File(path)
                    val valid = item.optBoolean("isValid", true) && dir.exists() && dir.isDirectory
                    if (dir.exists()) {
                        add(
                            InstalledSpeechModel(
                                id = item.getString("id"),
                                name = item.getString("name"),
                                engineId = item.getString("engineId"),
                                directoryPath = path,
                                sizeBytes = calculateDirectorySize(dir),
                                sourceLabel = item.optString("sourceLabel", "Local"),
                                installedAtMs = item.optLong("installedAtMs", 0L),
                                isValid = valid
                            )
                        )
                    }
                }
            }
            val resolvedActive = list.firstOrNull { it.id == activeId && it.isValid }?.id
                ?: list.firstOrNull { it.isValid }?.id
            ModelManagerState(
                models = list,
                activeModelId = resolvedActive,
                totalStorageBytes = list.sumOf { it.sizeBytes }
            )
        } catch (_: Exception) {
            ModelManagerState()
        }
    }

    private fun persistAndEmit(newState: ModelManagerState) {
        _state.value = newState
        val root = JSONObject().apply {
            put("activeModelId", newState.activeModelId ?: "")
            val arr = JSONArray()
            newState.models.forEach { m ->
                arr.put(
                    JSONObject().apply {
                        put("id", m.id)
                        put("name", m.name)
                        put("engineId", m.engineId)
                        put("directoryPath", m.directoryPath)
                        put("sizeBytes", m.sizeBytes)
                        put("sourceLabel", m.sourceLabel)
                        put("installedAtMs", m.installedAtMs)
                        put("isValid", m.isValid)
                    }
                )
            }
            put("models", arr)
        }
        indexFile.writeText(root.toString(2))
    }

    companion object {
        fun formatBytes(bytes: Long): String {
            if (bytes < 1024L) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024.0) return String.format("%.1f KB", kb)
            val mb = kb / 1024.0
            return String.format("%.1f MB", mb)
        }
    }
}
