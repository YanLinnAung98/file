package com.profilemanager

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    val errors: Int,
    val entryLimitHit: Boolean,
    val duplicateCheckCapped: Boolean
)

private fun analyzeStorage(
    root: File,
    isCancelled: () -> Boolean,
    onProgress: (scanned: Int, files: Int) -> Unit = { _, _ -> }
): StorageAnalysis {
    val canonicalRoot = root.canonicalFile
    val stack = ArrayDeque<File>().apply { add(canonicalRoot) }
    val visitedDirectories = hashSetOf(canonicalRoot.path)
    val files = mutableListOf<AnalyzedFile>()
    val sizeCandidates = mutableMapOf<Long, MutableList<File>>()
    var total = 0L
    var scanned = 0
    var errors = 0
    var entryLimitHit = false
    val maxEntries = 50_000
    while (stack.isNotEmpty() && scanned < maxEntries) {
        if (isCancelled()) throw CancellationException("Scan cancelled")
        val current = stack.removeLast()
        // A null listing (unreadable folder) is an error, not an empty
        // folder: count it so partial results are reported honestly.
        val children = runCatching { current.listFiles() }.getOrNull()
        if (children == null) { errors++; continue }
        for (child in children) {
            if (scanned >= maxEntries) {
                // Unprocessed children remain in this folder, even when the
                // directory stack happens to be empty at the stop point.
                entryLimitHit = true
                break
            }
            scanned++
            if (scanned % 500 == 0) onProgress(scanned, files.size)
            val path = try { child.canonicalFile } catch (_: Exception) { errors++; continue }
            if (!path.toPath().startsWith(canonicalRoot.toPath())) continue
            val relative = runCatching { canonicalRoot.toPath().relativize(path.toPath()).toString() }.getOrDefault("")
            // Segment compare: "Android/database" or "MyAndroid/data" must
            // not be treated as the protected Android/data folder.
            val segments = relative.split(File.separatorChar).filter { it.isNotEmpty() }
            if (segments.zipWithNext().any { (parent, name) ->
                    parent.equals("Android", true) &&
                        (name.equals("data", true) || name.equals("obb", true))
                }) continue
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
    val duplicateCandidateGroups = sizeCandidates.values.filter { it.size > 1 }
    // Partial-hash prefilter: same-size files are first grouped by a hash
    // of their first+last 64KB; only partial matches pay for a full
    // SHA-256. Exactness is unchanged (full hash still decides).
    fun partialHash(file: File): String? = runCatching {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = file.length()
        java.io.RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(minOf(64 * 1024L, length).toInt())
            raf.readFully(head); digest.update(head)
            if (length > 64 * 1024L) {
                val tail = ByteArray(64 * 1024)
                raf.seek(length - tail.size); raf.readFully(tail); digest.update(tail)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()
    val duplicateGroups = duplicateCandidateGroups
        .take(250)
        .flatMap { sameSize ->
            sameSize.groupBy { file ->
                if (isCancelled()) throw CancellationException("Scan cancelled")
                partialHash(file)
            }.filterKeys { it != null }.values.filter { it.size > 1 }
                .flatMap { partialMatches ->
                    partialMatches.groupBy { file ->
                        if (isCancelled()) throw CancellationException("Scan cancelled")
                        runCatching {
                            val digest = MessageDigest.getInstance("SHA-256")
                            FileInputStream(file).use { input ->
                                val buffer = ByteArray(256 * 1024)
                                while (true) {
                                    if (isCancelled()) throw CancellationException("Scan cancelled")
                                    val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n)
                                }
                            }
                            digest.digest().joinToString("") { "%02x".format(it) }
                        }.getOrNull()
                    }.filterKeys { it != null }.values.filter { it.size > 1 }.map { group ->
                        group.map { file -> AnalyzedFile(file, file.length()) }
                    }
                }
        }
        // Most reclaimable space first.
        .sortedByDescending { group ->
            (group.firstOrNull()?.size ?: 0L) * (group.size - 1).coerceAtLeast(0)
        }
    return StorageAnalysis(
        files.sortedByDescending { it.size }, total, scanned, duplicateGroups, errors,
        // Also hit when the cap was reached exactly with folders still queued.
        entryLimitHit = entryLimitHit || (scanned >= maxEntries && stack.isNotEmpty()),
        duplicateCheckCapped = duplicateCandidateGroups.size > 250
    )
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
    return String.format(Locale.US, "%.1f %s", amount, units[index])
}

@Composable
private fun StorageScanVisual() {
    val transition = rememberInfiniteTransition(label = "storage-scan")
    val rotation = transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "radar-rotation"
    )
    val pulse = transition.animateFloat(
        initialValue = 0.88f,
        targetValue = 1.08f,
        animationSpec = infiniteRepeatable(tween(900), repeatMode = RepeatMode.Reverse),
        label = "radar-pulse"
    )
    val primary = MaterialTheme.colorScheme.primary
    val onPrimary = MaterialTheme.colorScheme.onPrimary
    Box(Modifier.size(116.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val center = androidx.compose.ui.geometry.Offset(size.width / 2f, size.height / 2f)
            val radius = size.minDimension * 0.43f
            drawCircle(primary.copy(alpha = 0.10f), radius = radius)
            drawCircle(primary.copy(alpha = 0.28f), radius = radius * 0.72f, style = Stroke(width = 1.5.dp.toPx()))
            drawCircle(primary.copy(alpha = 0.20f), radius = radius * 0.42f, style = Stroke(width = 1.dp.toPx()))
            drawArc(
                color = primary,
                startAngle = rotation.value,
                sweepAngle = 88f,
                useCenter = false,
                topLeft = androidx.compose.ui.geometry.Offset(center.x - radius, center.y - radius),
                size = androidx.compose.ui.geometry.Size(radius * 2f, radius * 2f),
                style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round)
            )
            drawCircle(primary.copy(alpha = 0.55f), radius = 3.dp.toPx(),
                center = androidx.compose.ui.geometry.Offset(center.x + kotlin.math.cos(Math.toRadians(rotation.value.toDouble())).toFloat() * radius * 0.72f,
                    center.y + kotlin.math.sin(Math.toRadians(rotation.value.toDouble())).toFloat() * radius * 0.72f))
        }
        Surface(
            modifier = Modifier.size((48f * pulse.value).dp),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.primary,
            shadowElevation = 5.dp
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Storage, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(25.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StorageAnalyzerScreen(modifier: Modifier = Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var analysis by remember { mutableStateOf<StorageAnalysis?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Scan shared storage to find large files and exact duplicates.") }
    var selectedSection by remember { mutableStateOf("Large files") }
    var selectedMinimumSize by remember { mutableLongStateOf(100L * 1024L * 1024L) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    // Re-check access so returning from Android Settings updates the UI
    // without needing to leave and re-enter this screen.
    var accessGranted by remember { mutableStateOf(hasAnalyzerStorageAccess(context)) }
    LaunchedEffect(accessGranted) {
        while (!accessGranted) {
            delay(1000)
            accessGranted = hasAnalyzerStorageAccess(context)
        }
    }

    fun startScan() {
        accessGranted = hasAnalyzerStorageAccess(context)
        if (!accessGranted) {
            status = "Grant All files access in Android Settings before scanning shared storage."
            return
        }
        if (scanning) return
        scanning = true
        status = "Scanning storage…"
        scanJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    analyzeStorage(
                        android.os.Environment.getExternalStorageDirectory(),
                        isCancelled = { scanJob?.isCancelled == true },
                        onProgress = { scannedCount, fileCount ->
                            status = "Scanning storage… $scannedCount entries checked • " +
                                "$fileCount files found • စစ်ဆေးနေသည်…"
                        }
                    )
                }
                analysis = result
                status = buildString {
                    append("Scanned ${result.scannedCount} entries • ${result.files.size} files • " +
                        "${result.duplicateGroups.size} duplicate group(s)")
                    if (result.errors > 0) append(" • ${result.errors} unreadable")
                    if (result.entryLimitHit) append(" • stopped at the 50,000-entry safety limit, results are partial")
                    if (result.duplicateCheckCapped) append(" • duplicate check capped at 250 same-size groups")
                }
            } catch (cancelled: CancellationException) {
                status = "Scan cancelled. ရပ်လိုက်ပါပြီ — partial results were discarded."
                throw cancelled
            } catch (error: Throwable) {
                status = "Scan failed: ${error.message ?: "Unknown error"}"
            } finally {
                scanning = false
                scanJob = null
            }
        }
    }

    Column(modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Analytics, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Storage Analyzer • သိုလှောင်မှု စစ်ဆေးရန်", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text("Large files • Exact duplicates • သိုလှောင်မှု စစ်ဆေးရန်", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                val storageStats = remember(analysis, scanning) {
                    runCatching {
                        val stat = android.os.StatFs(android.os.Environment.getExternalStorageDirectory().path)
                        stat.totalBytes to stat.availableBytes
                    }.getOrNull()
                }
                storageStats?.let { (totalBytes, freeBytes) ->
                    val usedFraction = if (totalBytes > 0) 1f - freeBytes.toFloat() / totalBytes.toFloat() else 0f
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth()) {
                            Text("Internal storage • ဖုန်းသိုလှောင်မှု", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Text("${analyzerBytes(freeBytes)} free of ${analyzerBytes(totalBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        LinearProgressIndicator(progress = { usedFraction.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                }
                if (scanning) {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.58f)
                    ) {
                        Column(
                            Modifier.fillMaxWidth().padding(vertical = 18.dp, horizontal = 14.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(9.dp)
                        ) {
                            StorageScanVisual()
                            Text("Analyzing your storage • စစ်ဆေးနေသည်", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Text("Discovering files and calculating storage usage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            LinearProgressIndicator(Modifier.fillMaxWidth(0.78f))
                            Text("Scanning folders  •  Checking file sizes  •  Verifying duplicates (SHA-256)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
                            OutlinedButton(onClick = { scanJob?.cancel() }) {
                                Icon(Icons.Default.Close, null, modifier = Modifier.size(17.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Cancel scan • ရပ်မည်")
                            }
                        }
                    }
                } else {
                    Button(onClick = { startScan() }, enabled = !scanning, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.Refresh, null)
                        Spacer(Modifier.width(8.dp))
                        Text(if (analysis == null) "Scan storage • စစ်ဆေးရန်" else "Scan again • ပြန်စစ်ရန်")
                    }
                    Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        "Hidden folders, Android/data and Android/obb are skipped. Nothing is deleted here — this screen only reports.",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!accessGranted) {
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
                    }, modifier = Modifier.fillMaxWidth()) { Text("Grant storage access • ခွင့်ပြုရန်") }
                }
            }
        }
        analysis?.let { result ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Icon(Icons.Default.Storage, null, tint = MaterialTheme.colorScheme.primary)
                    Text(analyzerBytes(result.totalBytes), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Scanned file size • စစ်ပြီး အရွယ်အစား", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                } }
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Icon(Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary)
                    Text("${result.files.size}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("Files found • တွေ့သော file", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                } }
                Card(Modifier.weight(1f)) { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Icon(Icons.Default.WarningAmber, null, tint = MaterialTheme.colorScheme.tertiary)
                    Text("${result.duplicateGroups.sumOf { it.size - 1 }}", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "Duplicate copies • " + analyzerBytes(result.duplicateGroups.sumOf { group -> (group.firstOrNull()?.size ?: 0L) * (group.size - 1).coerceAtLeast(0) }) + " reclaimable",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis
                    )
                } }
            }
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                listOf("Large files" to "Large files • file ကြီးများ", "Duplicates" to "Duplicates • ထပ်တူများ")
                    .forEachIndexed { index, (value, label) ->
                        SegmentedButton(selected = selectedSection == value, onClick = { selectedSection = value },
                            shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
            }
            if (selectedSection == "Large files") {
                Text("Minimum file size • အနည်းဆုံး အရွယ်အစား", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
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
            if (selectedSection == "Large files") {
                val matching = result.files.filter { meetsMinimumFileSize(it.size, selectedMinimumSize) }
                val rows = matching.take(100)
                if (rows.isEmpty()) {
                    AnalyzerEmptyState(
                        if (selectedMinimumSize == 0L) "No files found in the scanned folders."
                        else "No files at or above ${analyzerBytes(selectedMinimumSize)}. Try a smaller minimum size."
                    )
                } else {
                    Text(
                        "Showing ${rows.size} of ${matching.size} matching files, largest first (maximum 100).",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(rows, key = { it.file.absolutePath }) { item -> AnalyzedFileRow(item) }
                    }
                }
            } else if (result.duplicateGroups.isEmpty()) {
                AnalyzerEmptyState("No exact duplicate files found. ထပ်တူဖိုင် မတွေ့ပါ။")
            } else {
                val shownGroups = result.duplicateGroups.take(50)
                Text(
                    "${result.duplicateGroups.size} duplicate group(s) • " +
                        analyzerBytes(result.duplicateGroups.sumOf { group -> (group.firstOrNull()?.size ?: 0L) * (group.size - 1).coerceAtLeast(0) }) +
                        " reclaimable if one copy of each is kept" +
                        if (result.duplicateGroups.size > shownGroups.size) " • showing first ${shownGroups.size} groups" else "",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    shownGroups.forEachIndexed { groupIndex, group ->
                        item(key = "dup-header-" + (group.firstOrNull()?.file?.absolutePath ?: groupIndex.toString())) {
                            Text(
                                "Group ${groupIndex + 1} • ${group.size} identical copies • ${analyzerBytes(group.firstOrNull()?.size ?: 0L)} each",
                                style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.padding(top = 6.dp)
                            )
                        }
                        items(group, key = { it.file.absolutePath }) { item -> AnalyzedFileRow(item) }
                    }
                }
            }
        } ?: Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun AnalyzerEmptyState(message: String) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(Icons.Default.CheckCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnalyzedFileRow(item: AnalyzedFile) {
    ListItem(
        modifier = Modifier.clip(RoundedCornerShape(12.dp)),
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface),
        headlineContent = { Text(item.file.name, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        supportingContent = {
            Text(item.file.parent ?: "", maxLines = 1, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        },
        trailingContent = { Text(analyzerBytes(item.size), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold) },
        leadingContent = { ProFileIcon(fileName = item.file.name, size = 40.dp) }
    )
}
