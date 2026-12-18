package com.profilemanager

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale

internal data class AnalyzedFile(val file: File, val size: Long)

internal fun meetsMinimumFileSize(size: Long, threshold: Long): Boolean = size >= threshold.coerceAtLeast(0L)
private data class StorageAnalysis(
    val files: List<AnalyzedFile>,
    val totalBytes: Long,
    val scannedCount: Int,
    val duplicateGroups: List<List<AnalyzedFile>>,
    val errors: Int
)

private fun analyzeStorage(root: File): StorageAnalysis {
    val canonicalRoot = root.canonicalFile
    val stack = ArrayDeque<File>().apply { add(canonicalRoot) }
    val visitedDirectories = hashSetOf(canonicalRoot.path)
    val files = mutableListOf<AnalyzedFile>()
    val sizeCandidates = mutableMapOf<Long, MutableList<File>>()
    var total = 0L
    var scanned = 0
    var errors = 0
    val maxEntries = 50_000
    while (stack.isNotEmpty() && scanned < maxEntries) {
        val current = stack.removeLast()
        val children = runCatching { current.listFiles() }.getOrElse { errors++; null } ?: continue
        for (child in children) {
            if (scanned >= maxEntries) break
            scanned++
            val path = try { child.canonicalFile } catch (_: Exception) { errors++; continue }
            if (!path.toPath().startsWith(canonicalRoot.toPath())) continue
            val relative = runCatching { canonicalRoot.toPath().relativize(path.toPath()).toString() }.getOrDefault("")
            if (relative.split(File.separatorChar).any { it.equals("Android", true) } &&
                (relative.contains("Android/data") || relative.contains("Android/obb"))) continue
            if (child.isDirectory) {
                if (!child.name.startsWith(".") && visitedDirectories.add(path.path)) stack.add(path)
            } else if (child.isFile && child.canRead()) {
                val size = child.length().coerceAtLeast(0L)
                total += size
                files.add(AnalyzedFile(child, size))
                if (size > 0L) sizeCandidates.getOrPut(size) { mutableListOf() }.add(child)
            }
        }
    }
    val duplicateGroups = sizeCandidates.values
        .filter { it.size > 1 }
        .take(250)
        .flatMap { sameSize ->
            sameSize.groupBy { file ->
                runCatching {
                    val digest = MessageDigest.getInstance("SHA-256")
                    FileInputStream(file).use { input ->
                        val buffer = ByteArray(256 * 1024)
                        while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
                    }
                    digest.digest().joinToString("") { "%02x".format(it) }
                }.getOrNull()
            }.filterKeys { it != null }.values.filter { it.size > 1 }.map { group ->
                group.map { file -> AnalyzedFile(file, file.length()) }
            }
        }
    return StorageAnalysis(files.sortedByDescending { it.size }, total, scanned, duplicateGroups, errors)
}

private fun hasAnalyzerStorageAccess(context: android.content.Context): Boolean {
    return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
        android.os.Environment.isExternalStorageManager()
    } else {
        androidx.core.content.ContextCompat.checkSelfPermission(
            context, android.Manifest.permission.READ_EXTERNAL_STORAGE
        ) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

private fun analyzerBytes(value: Long): String {
    if (value < 1024) return "$value B"
    val units = listOf("KB", "MB", "GB", "TB")
    var amount = value.toDouble()
    var index = -1
    do { amount /= 1024.0; index++ } while (amount >= 1024.0 && index < units.lastIndex)
    return String.format(Locale.getDefault(), "%.1f %s", amount, units[index])
}

@Composable
fun StorageAnalyzerScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var analysis by remember { mutableStateOf<StorageAnalysis?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Scan shared storage to find large files and exact duplicates.") }
    var selectedSection by remember { mutableStateOf("Large files") }
    var selectedMinimumSize by remember { mutableLongStateOf(100L * 1024L * 1024L) }

    fun startScan() {
        if (!hasAnalyzerStorageAccess(context)) {
            status = "Grant All files access in Android Settings before scanning shared storage."
            return
        }
        scanning = true
        status = "Scanning storage…"
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { analyzeStorage(android.os.Environment.getExternalStorageDirectory()) }
            }
            analysis = result.getOrNull()
            status = result.fold(
                { "Scanned ${it.scannedCount} entries • ${it.errors} unreadable folders/files" },
                { "Scan failed: ${it.message ?: "Unknown error"}" }
            )
            scanning = false
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Analytics, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Storage Analyzer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Large files • Exact duplicates • Storage usage", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Button(onClick = { startScan() }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
                    if (scanning) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, null)
                    Spacer(Modifier.width(8.dp))
                    Text(if (scanning) "Scanning…" else "Scan storage")
                }
                Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!hasAnalyzerStorageAccess(context)) {
                    Text("All files access is required to scan shared storage. Android/data and Android/obb are intentionally skipped.", style = MaterialTheme.typography.labelSmall)
                    OutlinedButton(onClick = {
                        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                            runCatching {
                                context.startActivity(android.content.Intent(
                                    android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                    android.net.Uri.parse("package:" + context.packageName)
                                ))
                            }.onFailure {
                                runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                            }
                        } else {
                            context.startActivity(android.content.Intent(
                                android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                android.net.Uri.parse("package:" + context.packageName)
                            ))
                        }
                    }, modifier = Modifier.fillMaxWidth()) { Text("Grant storage access") }
                }
            }
        }
        analysis?.let { result ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) {
                    Icon(Icons.Default.Storage, null, tint = MaterialTheme.colorScheme.primary)
                    Text(analyzerBytes(result.totalBytes), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Scanned file size", style = MaterialTheme.typography.labelSmall)
                } }
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) {
                    Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
                    Text("${result.files.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Files found", style = MaterialTheme.typography.labelSmall)
                } }
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp)) {
                    Icon(Icons.Default.WarningAmber, null, tint = MaterialTheme.colorScheme.tertiary)
                    Text("${result.duplicateGroups.sumOf { it.size - 1 }}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("Duplicate copies", style = MaterialTheme.typography.labelSmall)
                } }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Large files", "Duplicates").forEachIndexed { index, label ->
                    SegmentedButton(selected = selectedSection == label, onClick = { selectedSection = label },
                        shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
                }
            }
            if (selectedSection == "Large files") {
                Text("Minimum file size", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("100 MB" to 100L, "500 MB" to 500L, "1 GB" to 1024L, "All" to 0L).forEachIndexed { index, option ->
                        SegmentedButton(
                            selected = selectedMinimumSize == option.second * 1024L * 1024L,
                            onClick = { selectedMinimumSize = option.second * 1024L * 1024L },
                            shape = SegmentedButtonDefaults.itemShape(index, 4)
                        ) { Text(option.first) }
                    }
                }
            }
            val rows = if (selectedSection == "Large files") {
                result.files.filter { meetsMinimumFileSize(it.size, selectedMinimumSize) }.take(100)
            } else result.duplicateGroups.flatten().take(100)
            if (rows.isEmpty()) {
                Text(
                    if (selectedSection == "Large files") {
                        if (selectedMinimumSize == 0L) "No files found." else "No files at or above ${analyzerBytes(selectedMinimumSize)}."
                    } else "No exact duplicate files found.",
                    style = MaterialTheme.typography.bodyMedium
                )
            } else {
                if (selectedSection == "Large files") {
                    Text("Showing ${rows.size.coerceAtMost(100)} largest matching files (maximum 100).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(rows, key = { it.file.absolutePath }) { item ->
                        ListItem(
                            headlineContent = { Text(item.file.name, maxLines = 1) },
                            supportingContent = { Text(item.file.parent ?: "", maxLines = 1) },
                            trailingContent = { Text(analyzerBytes(item.size), style = MaterialTheme.typography.labelMedium) },
                            leadingContent = { Icon(Icons.Default.Folder, null) }
                        )
                        HorizontalDivider()
                    }
                }
            }
        } ?: Spacer(Modifier.weight(1f))
    }
}
