package com.profilemanager

import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    var destinationUri by remember { mutableStateOf<Uri?>(null) }
    var files by remember { mutableStateOf<List<VideoEntry>>(emptyList()) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var history by remember { mutableStateOf<List<TransferJob>>(emptyList()) }
    var status by remember { mutableStateOf("Connect a USB drive or SD card reader to begin.") }
    var scanning by remember { mutableStateOf(false) }
    var freeBytes by remember { mutableLongStateOf(runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)) }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                scope.launch {
                    scanning = true
                    status = "Scanning source media..."
                    files = withContext(Dispatchers.IO) { VideoScanner.scan(context, uri) }
                    selected = emptySet()
                    status = "Found " + files.size + " MP4 / MOV videos."
                    scanning = false
                }
            } catch (error: Exception) {
                status = "Cannot access source folder: " + error.message
                scanning = false
            }
        }
    }
    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                val documentId = DocumentsContract.getTreeDocumentId(uri)
                val volumeId = documentId.substringBefore(':')
                if (!volumeId.equals("primary", ignoreCase = true)) {
                    status = "Please choose a folder under Internal shared storage, not an SD card."
                } else {
                    context.contentResolver.takePersistableUriPermission(
                        uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                    )
                    destinationUri = uri
                    status = "Internal destination folder selected."
                }
            } catch (error: Exception) {
                status = "Cannot confirm internal destination: " + error.message
            }
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            history = TransferQueue.all(context)
            freeBytes = runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)
            delay(1000)
        }
    }

    val activeCount = history.count { it.state == "Queued" || it.state == "Running" || it.state == "Finalizing" }
    val selectedFiles = files.filter { it.uri.toString() in selected }
    val selectedBytes = selectedFiles.sumOf { it.size }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(topBar = {
            TopAppBar(title = {
                Column {
                    Text("PRO FILE MANAGER")
                    Text("EDITOR EDITION • PHASE 3", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }, actions = {
                IconButton(onClick = { sourcePicker.launch(null) }) {
                    Icon(Icons.Default.Usb, contentDescription = "Choose source")
                }
            })
        }) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Card {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("TRANSFER WORKSPACE", style = MaterialTheme.typography.titleMedium)
                            Text(status)
                            Text(activeCount.toString() + " jobs queued or running • " + history.size + " history records", style = MaterialTheme.typography.bodySmall)
                            Text("Approx. internal free space: " + formatBytes(freeBytes), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sourcePicker.launch(null) }, modifier = Modifier.weight(1f), enabled = !scanning) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Source")
                        }
                        OutlinedButton(onClick = { destinationPicker.launch(null) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Folder, null); Spacer(Modifier.width(6.dp)); Text("Destination")
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Column {
                            Text("Video files", style = MaterialTheme.typography.titleLarge)
                            Text(selected.size.toString() + " selected • " + formatBytes(selectedBytes), style = MaterialTheme.typography.bodySmall)
                        }
                        TextButton(onClick = {
                            selected = if (selected.size == files.size) emptySet() else files.map { it.uri.toString() }.toSet()
                        }) { Text(if (selected.size == files.size && files.isNotEmpty()) "Clear" else "Select all") }
                    }
                }
                if (files.isEmpty()) {
                    item {
                        Card {
                            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                if (scanning) CircularProgressIndicator() else Icon(Icons.Default.VideoLibrary, null, Modifier.size(42.dp))
                                Spacer(Modifier.height(8.dp))
                                Text(if (scanning) "Scanning..." else "No videos loaded")
                                Text("Select a USB / SD card folder to find MP4 and MOV files.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                items(files, key = { it.uri.toString() }) { entry ->
                    Card(onClick = {
                        val key = entry.uri.toString()
                        selected = if (key in selected) selected - key else selected + key
                    }) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = entry.uri.toString() in selected, onCheckedChange = { checked ->
                                selected = if (checked) selected + entry.uri.toString() else selected - entry.uri.toString()
                            })
                            Column(Modifier.weight(1f)) {
                                Text(entry.name, maxLines = 2)
                                Text(formatBytes(entry.size) + " • " + entry.mime, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
                item {
                    Button(
                        enabled = selectedFiles.isNotEmpty() && destinationUri != null && !scanning,
                        modifier = Modifier.fillMaxWidth(),
                        onClick = {
                            val dest = destinationUri ?: return@Button
                            val required = selectedBytes + 128L * 1024L * 1024L
                            val available = runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)
                            if (available < required) {
                                status = "Not enough internal storage. Need about " + formatBytes(required) + " including a 128 MB safety reserve; available " + formatBytes(available) + "."
                            } else {
                                selectedFiles.forEach { entry ->
                                    TransferQueue.enqueue(context, entry.uri, dest, entry.name, entry.size)
                                }
                                status = selectedFiles.size.toString() + " file(s) added to the durable transfer queue."
                                selected = emptySet()
                            }
                        }
                    ) {
                        Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Add selected files to queue")
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Transfer Queue & History", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { history = TransferQueue.all(context) }) { Icon(Icons.Default.Refresh, contentDescription = "Refresh history") }
                    }
                }
                if (history.isEmpty()) {
                    item { Text("No transfer history yet.", style = MaterialTheme.typography.bodySmall) }
                }
                items(history, key = { it.id }) { job ->
                    Card {
                        Column(Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(job.fileName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2)
                                AssistChip(onClick = {}, label = { Text(job.state) })
                            }
                            Text(formatBytes(job.size) + " • " + job.message, style = MaterialTheme.typography.bodySmall)
                            if (job.state == "Running" || job.state == "Queued" || job.state == "Finalizing") {
                                LinearProgressIndicator(progress = { job.progress / 100f }, modifier = Modifier.fillMaxWidth())
                                if (job.state != "Finalizing") {
                                    Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                        TextButton(onClick = {
                                            val cancelled = TransferQueue.cancel(context, job)
                                            status = if (cancelled) {
                                                "Cancellation requested for " + job.fileName
                                            } else {
                                                "This transfer has already entered finalizing or is no longer cancellable."
                                            }
                                            history = TransferQueue.all(context)
                                        }) { Icon(Icons.Default.Cancel, null); Text("Cancel") }
                                    }
                                }
                            } else if (job.state == "Failed" || job.state == "Interrupted" || job.state == "Cancelled") {
                                Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
                                    TextButton(onClick = {
                                        TransferQueue.retry(context, job)
                                        history = TransferQueue.all(context)
                                        status = "Retry queued for " + job.fileName
                                    }) { Icon(Icons.Default.Refresh, null); Text("Retry") }
                                }
                            }
                        }
                    }
                }
                item {
                    Text("Safety: each video is copied to a temporary file, then SHA-256 is checked by reading the destination before finalizing. Keep the original card connected and do not erase it until you have independently confirmed the backup.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
                        result += VideoEntry(file.uri, name, file.length(), file.type ?: if (ext == "mov") "video/quicktime" else "video/mp4")
                    }
                }
            }
        }
        walk(root)
        return result.sortedBy { it.name.lowercase() }
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return DecimalFormat("#,##0.##").format(value) + " " + units[index]
}
