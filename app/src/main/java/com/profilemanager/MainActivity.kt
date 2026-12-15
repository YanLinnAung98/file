package com.profilemanager

import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.StatFs
import android.provider.DocumentsContract
import android.widget.MediaController
import android.widget.VideoView
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.text.DateFormat
import java.util.Date

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ProFileManagerApp() }
    }
}

private data class VideoEntry(
    val uri: Uri,
    val name: String,
    val size: Long,
    val mime: String,
    val modified: Long
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProFileManagerApp() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var folderStack by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var folders by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var files by remember { mutableStateOf<List<VideoEntry>>(emptyList()) }
    var catalog by remember { mutableStateOf<List<VideoEntry>>(emptyList()) }
    var destinationUri by remember { mutableStateOf<Uri?>(null) }
    var selected by remember { mutableStateOf<Set<String>>(emptySet()) }
    var history by remember { mutableStateOf<List<TransferJob>>(emptyList()) }
    var status by remember { mutableStateOf("Connect a USB drive or SD card reader to begin.") }
    var scanning by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var sortMode by remember { mutableStateOf("Name A–Z") }
    var sortExpanded by remember { mutableStateOf(false) }
    var previewEntry by remember { mutableStateOf<VideoEntry?>(null) }
    var detailJob by remember { mutableStateOf<TransferJob?>(null) }
    var freeBytes by remember { mutableLongStateOf(runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)) }

    fun scanFolder(folder: DocumentFile) {
        scanning = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val childFolders = mutableListOf<DocumentFile>()
                    val childVideos = mutableListOf<VideoEntry>()
                    folder.listFiles().forEach { child ->
                        if (child.isDirectory) childFolders.add(child)
                        else {
                            val name = child.name ?: return@forEach
                            val extension = name.substringAfterLast('.', "").lowercase()
                            if (extension == "mp4" || extension == "mov") {
                                childVideos.add(VideoEntry(
                                    child.uri, name, child.length().coerceAtLeast(0L),
                                    child.type ?: if (extension == "mov") "video/quicktime" else "video/mp4",
                                    child.lastModified()
                                ))
                            }
                        }
                    }
                    childFolders.sortedBy { it.name?.lowercase().orEmpty() } to childVideos
                }
            }
            result.onSuccess { pair ->
                folders = pair.first
                files = pair.second
                catalog = (catalog.filterNot { old -> pair.second.any { it.uri == old.uri } } + pair.second)
                status = "Opened " + (folder.name ?: "source folder") + " • " + pair.second.size + " videos • " + pair.first.size + " folders"
            }.onFailure {
                status = "Cannot read this folder: " + (it.message ?: "Storage provider error")
                folders = emptyList()
                files = emptyList()
            }
            scanning = false
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                val root = DocumentFile.fromTreeUri(context, uri) ?: throw IllegalStateException("Cannot open selected source folder")
                folderStack = listOf(root)
                catalog = emptyList()
                selected = emptySet()
                query = ""
                scanFolder(root)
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
                    status = "Choose a folder under Internal shared storage, not an SD card."
                } else {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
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

    val currentFolder = folderStack.lastOrNull()
    val visibleFiles = files.filter { it.name.contains(query.trim(), ignoreCase = true) }.let { filtered ->
        when (sortMode) {
            "Name Z–A" -> filtered.sortedByDescending { it.name.lowercase() }
            "Largest first" -> filtered.sortedByDescending { it.size }
            "Smallest first" -> filtered.sortedBy { it.size }
            "Newest first" -> filtered.sortedByDescending { it.modified }
            "Oldest first" -> filtered.sortedBy { it.modified }
            else -> filtered.sortedBy { it.name.lowercase() }
        }
    }
    val selectedFiles = catalog.filter { it.uri.toString() in selected }
    val selectedBytes = selectedFiles.sumOf { it.size }
    val activeCount = history.count { it.state in setOf("Queued", "Running", "Finalizing") }

    MaterialTheme(colorScheme = darkColorScheme()) {
        Scaffold(topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("PRO FILE MANAGER", style = MaterialTheme.typography.titleMedium)
                        Text("EDITOR WORKSPACE • PHASE 4", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                },
                navigationIcon = {
                    if (folderStack.size > 1) {
                        IconButton(onClick = {
                            folderStack = folderStack.dropLast(1)
                            folderStack.lastOrNull()?.let(::scanFolder)
                        }) { Icon(Icons.Default.ArrowBack, contentDescription = "Back to parent folder") }
                    }
                },
                actions = {
                    IconButton(onClick = { sourcePicker.launch(null) }) {
                        Icon(Icons.Default.Usb, contentDescription = "Choose source")
                    }
                }
            )
        }) { padding ->
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(top = 12.dp, bottom = 28.dp)
            ) {
                item {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text("TRANSFER WORKSPACE", style = MaterialTheme.typography.titleSmall)
                                Spacer(Modifier.weight(1f))
                                AssistChip(onClick = {}, label = { Text(activeCount.toString() + " active") })
                            }
                            Text(status, style = MaterialTheme.typography.bodyMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                Column {
                                    Text("INTERNAL FREE", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(formatBytes(freeBytes), style = MaterialTheme.typography.titleMedium)
                                }
                                Column {
                                    Text("SELECTED", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(selected.size.toString() + " • " + formatBytes(selectedBytes), style = MaterialTheme.typography.titleMedium)
                                }
                            }
                        }
                    }
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sourcePicker.launch(null) }, modifier = Modifier.weight(1f), enabled = !scanning) {
                            Icon(Icons.Default.FolderOpen, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Browse Source")
                        }
                        OutlinedButton(onClick = { destinationPicker.launch(null) }, modifier = Modifier.weight(1f)) {
                            Icon(Icons.Default.Folder, null)
                            Spacer(Modifier.width(6.dp))
                            Text("Destination")
                        }
                    }
                }
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("FOLDER BROWSER", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                folderStack.joinToString(" / ") { it.name ?: "Folder" }.ifBlank { "No source selected" },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { currentFolder?.let(::scanFolder) }, enabled = currentFolder != null && !scanning) {
                                Icon(Icons.Default.Refresh, contentDescription = "Refresh folder")
                            }
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        placeholder = { Text("Search videos in this folder") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                                Icon(Icons.Default.Close, contentDescription = "Clear search")
                            }
                        }
                    )
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("Media Library", style = MaterialTheme.typography.titleLarge)
                            Text(visibleFiles.size.toString() + " videos • " + folders.size + " folders", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Box {
                            TextButton(onClick = { sortExpanded = true }) {
                                Icon(Icons.Default.Sort, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Sort")
                            }
                            DropdownMenu(expanded = sortExpanded, onDismissRequest = { sortExpanded = false }) {
                                listOf("Name A–Z", "Name Z–A", "Largest first", "Smallest first", "Newest first", "Oldest first").forEach { option ->
                                    DropdownMenuItem(
                                        text = { Text(option) },
                                        onClick = { sortMode = option; sortExpanded = false },
                                        trailingIcon = if (sortMode == option) ({ Icon(Icons.Default.Check, null) }) else null
                                    )
                                }
                            }
                        }
                    }
                }
                if (scanning) {
                    item {
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Text("Reading folder contents…", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (folders.isNotEmpty()) {
                    item { Text("FOLDERS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(folders, key = { "folder:" + it.uri }) { folder ->
                        Card(
                            modifier = Modifier.fillMaxWidth().clickable {
                                folderStack = folderStack + folder
                                query = ""
                                scanFolder(folder)
                            },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Folder, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(folder.name ?: "Unnamed folder", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Icon(Icons.Default.ChevronRight, contentDescription = "Open folder")
                            }
                        }
                    }
                }
                if (visibleFiles.isNotEmpty()) {
                    item { Text("VIDEOS", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    items(visibleFiles, key = { it.uri.toString() }) { entry ->
                        val isSelected = entry.uri.toString() in selected
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
                            )
                        ) {
                            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(
                                    checked = isSelected,
                                    onCheckedChange = { checked ->
                                        selected = if (checked) selected + entry.uri.toString() else selected - entry.uri.toString()
                                    }
                                )
                                Icon(Icons.Default.VideoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(
                                    Modifier.weight(1f).clickable { previewEntry = entry },
                                    verticalArrangement = Arrangement.spacedBy(3.dp)
                                ) {
                                    Text(entry.name, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(formatBytes(entry.size) + " • " + entry.mime, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                IconButton(onClick = { previewEntry = entry }) {
                                    Icon(Icons.Default.PlayCircle, contentDescription = "Preview video")
                                }
                            }
                        }
                    }
                }
                if (currentFolder != null && folders.isEmpty() && visibleFiles.isEmpty() && !scanning) {
                    item {
                        Card {
                            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.VideoLibrary, contentDescription = null, modifier = Modifier.size(38.dp))
                                Spacer(Modifier.height(8.dp))
                                Text(if (query.isBlank()) "This folder is empty" else "No matching videos")
                                Text("Browse another folder or change your search.", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = {
                            val currentUris = files.map { it.uri.toString() }.toSet()
                            selected = if (currentUris.isNotEmpty() && currentUris.all { it in selected }) selected - currentUris else selected + currentUris
                        }, enabled = files.isNotEmpty()) { Text("Select / clear this folder") }
                        Spacer(Modifier.weight(1f))
                        Text(selected.size.toString() + " selected", style = MaterialTheme.typography.labelMedium)
                    }
                    Button(
                        onClick = {
                            val dest = destinationUri ?: return@Button
                            val required = selectedBytes + 128L * 1024L * 1024L
                            val available = runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)
                            if (available < required) {
                                status = "Not enough internal storage. Need " + formatBytes(required) + " including the 128 MiB reserve; available " + formatBytes(available) + "."
                            } else {
                                selectedFiles.forEach { entry -> TransferQueue.enqueue(context, entry.uri, dest, entry.name, entry.size) }
                                status = selectedFiles.size.toString() + " file(s) added to the durable queue."
                                selected = emptySet()
                            }
                        },
                        enabled = selectedFiles.isNotEmpty() && destinationUri != null && !scanning,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.AddToQueue, null)
                        Spacer(Modifier.width(8.dp))
                        Text("Add selected videos to transfer queue")
                    }
                    if (destinationUri == null) {
                        Text("Choose an Internal Storage destination before adding files.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Transfer Queue & History", style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick = { history = TransferQueue.all(context) }) {
                            Icon(Icons.Default.Refresh, contentDescription = "Refresh transfer history")
                        }
                    }
                }
                if (history.isEmpty()) item { Text("No transfer history yet.", style = MaterialTheme.typography.bodySmall) }
                items(history, key = { it.id }) { job ->
                    Card(
                        modifier = Modifier.fillMaxWidth().clickable { detailJob = job },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                    ) {
                        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(job.fileName, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                AssistChip(onClick = { detailJob = job }, label = { Text(job.state) })
                            }
                            Text(formatBytes(job.size) + " • " + job.message, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            if (job.state in setOf("Running", "Queued", "Finalizing")) {
                                LinearProgressIndicator(progress = { job.progress.coerceIn(0, 100) / 100f }, modifier = Modifier.fillMaxWidth())
                                Text(job.progress.toString() + "% • Tap for transfer details", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (job.state != "Finalizing") {
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        TextButton(onClick = {
                                            val cancelled = TransferQueue.cancel(context, job)
                                            status = if (cancelled) "Cancellation requested for " + job.fileName else "This transfer is no longer cancellable."
                                            history = TransferQueue.all(context)
                                        }) {
                                            Icon(Icons.Default.Cancel, null)
                                            Text("Cancel")
                                        }
                                    }
                                }
                            } else {
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("Tap to inspect full details", modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (job.state in setOf("Failed", "Interrupted", "Cancelled")) {
                                        TextButton(onClick = {
                                            TransferQueue.retry(context, job)
                                            history = TransferQueue.all(context)
                                            status = "Retry queued for " + job.fileName
                                        }) {
                                            Icon(Icons.Default.Refresh, null)
                                            Text("Retry")
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                item {
                    Text(
                        "Safety: each video is copied to a temporary file and verified with SHA-256 before finalizing. Keep the original USB / SD media until you have independently confirmed the backup.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }

    previewEntry?.let { entry ->
        AlertDialog(
            onDismissRequest = { previewEntry = null },
            title = { Text(entry.name, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AndroidView(
                        modifier = Modifier.fillMaxWidth().height(220.dp),
                        factory = { viewContext ->
                            VideoView(viewContext).apply {
                                val controller = MediaController(viewContext)
                                controller.setAnchorView(this)
                                setMediaController(controller)
                                setVideoURI(entry.uri)
                                setOnPreparedListener { player -> player.start() }
                            }
                        }
                    )
                    Text(formatBytes(entry.size) + " • " + entry.mime, style = MaterialTheme.typography.bodySmall)
                }
            },
            confirmButton = { TextButton(onClick = { previewEntry = null }) { Text("Close") } }
        )
    }

    detailJob?.let { job ->
        AlertDialog(
            onDismissRequest = { detailJob = null },
            title = { Text("Transfer Details") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    DetailLine("File", job.fileName)
                    DetailLine("Status", job.state)
                    DetailLine("Progress", job.progress.toString() + "%")
                    DetailLine("Size", formatBytes(job.size))
                    DetailLine("Created", DateFormat.getDateTimeInstance().format(Date(job.createdAt)))
                    DetailLine("Attempts", job.attempt.toString())
                    DetailLine("Source URI", job.sourceUri)
                    DetailLine("Destination URI", job.destinationUri)
                    DetailLine("Message", job.message)
                }
            },
            confirmButton = { TextButton(onClick = { detailJob = null }) { Text("Close") } }
        )
    }
}

@Composable
private fun DetailLine(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
        Text(value, style = MaterialTheme.typography.bodySmall)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do {
        value /= 1024.0
        index++
    } while (value >= 1024 && index < units.lastIndex)
    return DecimalFormat("#,##0.##").format(value) + " " + units[index]
}
