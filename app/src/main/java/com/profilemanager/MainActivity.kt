package com.profilemanager

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ProFileManagerApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProFileManagerApp() {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var sourceUri by remember { mutableStateOf<Uri?>(null) }
    var destinationUri by remember { mutableStateOf<Uri?>(null) }
    var files by remember { mutableStateOf<List<VideoEntry>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var status by remember { mutableStateOf("Connect a USB drive or SD card reader to begin.") }
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var progressLabel by remember { mutableStateOf("") }

    val sourcePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
            sourceUri = uri
            scope.launch {
                status = "Scanning source..."
                files = withContext(Dispatchers.IO) { VideoScanner.scan(context, uri) }
                selected = emptySet()
                status = "Found ${files.size} MP4 / MOV videos."
            }
        }
    }
    val destinationPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(
                uri,
                android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
            destinationUri = uri
            status = "Destination folder selected."
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            val prefs = context.getSharedPreferences("transfer_state", android.content.Context.MODE_PRIVATE)
            busy = prefs.getBoolean("running", false)
            val pct = prefs.getInt("progress", 0)
            progress = pct / 100f
            val savedStatus = prefs.getString("status", null)
            if (!savedStatus.isNullOrBlank()) status = savedStatus
            progressLabel = if (busy) "${pct}% • Background transfer" else ""
            delay(900)
        }
    }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Column {
                            Text("PRO FILE MANAGER")
                            Text("EDITOR EDITION", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary)
                        }
                    },
                    actions = {
                        IconButton(onClick = { sourcePicker.launch(null) }) {
                            Icon(Icons.Default.Usb, contentDescription = "Choose source")
                        }
                    }
                )
            }
        ) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("TRANSFER WORKSPACE", style = MaterialTheme.typography.titleMedium)
                            Text(status, style = MaterialTheme.typography.bodyMedium)
                            LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                            if (progressLabel.isNotBlank()) Text(progressLabel)
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sourcePicker.launch(null) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.FolderOpen, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Source")
                        }
                        OutlinedButton(onClick = { destinationPicker.launch(null) },
                            modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Folder, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Destination")
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()) {
                        Column {
                            Text("Video files", style = MaterialTheme.typography.titleLarge)
                            Text("${selected.size} selected • ${formatBytes(files.filter { it.uri.toString() in selected }.sumOf { it.size })}",
                                style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            selected = if (selected.size == files.size) emptySet()
                                else files.map { it.uri.toString() }.toSet()
                        }) { Text(if (selected.size == files.size && files.isNotEmpty()) "Clear" else "Select all") }
                    }
                }
                if (files.isEmpty()) {
                    item {
                        Card {
                            Column(Modifier.fillMaxWidth().padding(24.dp),
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.VideoLibrary, null, Modifier.size(42.dp))
                                Spacer(Modifier.height(8.dp))
                                Text("No videos loaded")
                                Text("Choose the USB / SD card folder to scan MP4 and MOV files.",
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                items(files, key = { it.uri.toString() }) { entry ->
                    Card(onClick = {
                        val key = entry.uri.toString()
                        selected = if (key in selected) selected - key else selected + key
                    }) {
                        Row(Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = entry.uri.toString() in selected, onCheckedChange = { checked ->
                                selected = if (checked) selected + entry.uri.toString()
                                    else selected - entry.uri.toString()
                            })
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, maxLines = 2)
                                Text("${formatBytes(entry.size)} • ${entry.mime}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item {
                    Button(
                        enabled = !busy && selected.isNotEmpty() && destinationUri != null,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val dest = destinationUri ?: return@Button
                            val chosen = files.filter { it.uri.toString() in selected }
                            val uris = ArrayList(chosen.map { it.uri.toString() })
                            val names = ArrayList(chosen.map { it.name })
                            val sizes = chosen.map { it.size }.toLongArray()
                            busy = true
                            progress = 0f
                            progressLabel = "Starting background transfer..."
                            status = "Transfer running. Keep the USB / SD card connected."
                            context.getSharedPreferences("transfer_state", android.content.Context.MODE_PRIVATE)
                                .edit().putBoolean("running", true).putString("status", status)
                                .putInt("progress", 0).apply()
                            try {
                                TransferForegroundService.start(
                                    context, uris, names, sizes, dest.toString()
                                )
                                selected = emptySet()
                            } catch (error: Exception) {
                                busy = false
                                status = "Could not start transfer: ${error.message}"
                                context.getSharedPreferences("transfer_state", android.content.Context.MODE_PRIVATE)
                                    .edit().putBoolean("running", false).putString("status", status).apply()
                            }
                        }
                    ) {
                        if (busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.ContentCopy, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (busy) "Copying..." else "Copy selected videos")
                    }
                }
                item {
                    Text("Safety note: this starter build copies files and verifies the copied byte count. SHA-256 verification, resumable transfers and background transfer service are scheduled for the next development phase.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private data class VideoEntry(val uri: Uri, val name: String, val size: Long, val mime: String)

private object VideoScanner {
    fun scan(context: android.content.Context, treeUri: Uri): List<VideoEntry> {
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val result = mutableListOf<VideoEntry>()
        fun walk(folder: DocumentFile) {
            folder.listFiles().forEach { file ->
                if (file.isDirectory) walk(file)
                else {
                    val name = file.name ?: return@forEach
                    val ext = name.substringAfterLast('.', "").lowercase()
                    if (ext == "mp4" || ext == "mov") {
                        result += VideoEntry(file.uri, name, file.length(),
                            file.type ?: if (ext == "mov") "video/quicktime" else "video/mp4")
                    }
                }
            }
        }
        walk(root)
        return result.sortedBy { it.name.lowercase() }
    }
}

private object TransferEngine {
    suspend fun copyBatch(
        context: android.content.Context,
        entries: List<VideoEntry>,
        destinationTree: Uri,
        onProgress: (Long, Long, String) -> Unit
    ): String = withContext(Dispatchers.IO) {
        val root = DocumentFile.fromTreeUri(context, destinationTree)
            ?: return@withContext "Error: destination folder is unavailable."
        val total = entries.sumOf { it.size }.coerceAtLeast(1L)
        var copied = 0L
        var completed = 0
        var failed = 0

        for (entry in entries) {
            try {
                val source = context.contentResolver.openInputStream(entry.uri)
                    ?: throw IllegalStateException("Cannot open source")
                val safeName = entry.name
                if (root.findFile(safeName) != null) {
                    failed++
                    source.close()
                    continue
                }
                val tempName = ".$safeName.profilemanager-part"
                root.findFile(tempName)?.delete()
                val temp = root.createFile("application/octet-stream", tempName)
                    ?: throw IllegalStateException("Cannot create destination file")
                var fileBytes = 0L
                source.use { input ->
                    context.contentResolver.openOutputStream(temp.uri, "w")?.use { output ->
                        val buffer = ByteArray(1024 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            fileBytes += count
                            copied += count
                            onProgress(copied, total, "Copying ${entry.name}")
                        }
                        output.flush()
                    } ?: throw IllegalStateException("Cannot write destination")
                }
                if (fileBytes != entry.size) {
                    temp.delete()
                    throw IllegalStateException("Size verification failed")
                }
                if (!temp.renameTo(safeName)) {
                    temp.delete()
                    throw IllegalStateException("Could not finalize copied file")
                }
                completed++
            } catch (_: Exception) {
                failed++
            }
        }
        onProgress(total, total, "Transfer finished")
        "Completed: $completed • Skipped / failed: $failed"
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return "${DecimalFormat("#,##0.##").format(value)} ${units[index]}"
}
