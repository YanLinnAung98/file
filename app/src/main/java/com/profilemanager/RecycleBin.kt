package com.profilemanager

import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.provider.DocumentsContract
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

data class RecycleBinItem(
    val id: String,
    val name: String,
    val originalPath: String,
    val binPath: String,
    val size: Long,
    val isDirectory: Boolean,
    val deletedAt: Long,
    /** Metadata written BEFORE the move; cleared once the item is in the bin. */
    val pending: Boolean = false
)

enum class RestoreOutcome { SUCCESS, SUCCESS_WITH_NOTE, CONFLICT, FAILED }

/**
 * Recycle Bin for phone internal storage.
 *
 * Bin files live in the app-specific external folder
 * (Android/data/<app>/files/RecycleBin) with a .nomedia marker, so they
 * never appear in Gallery/MediaStore and same-volume items are moved by
 * rename (instant, no copy) whenever Android allows it. Items that cannot
 * be renamed (SAF-only access) are stream-copied with a size check first
 * and the original is deleted only after the bin copy is complete; if the
 * original cannot be deleted the bin copy is removed again, so a delete
 * never silently duplicates or loses a file.
 *
 * USB/SD (removable volume) items are NOT binned: copying them to the phone
 * bin could take very long and fill phone storage without the user asking.
 * They stay permanent deletes and the confirmation dialog says so clearly.
 */
object RecycleBin {
    private const val PREFS = "recycle_bin"
    private const val KEY_ITEMS = "items"
    const val SETTINGS_PREFS = "file_manager_settings"
    const val KEY_AUTO_DELETE_DAYS = "recycle_auto_delete_days"

    fun binDir(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        val dir = File(base, "RecycleBin")
        if (!dir.exists()) dir.mkdirs()
        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) runCatching { noMedia.createNewFile() }
        return dir
    }

    @Synchronized
    fun items(context: Context): List<RecycleBinItem> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_ITEMS, "[]") ?: "[]"
        val parsed = try {
            val array = JSONArray(raw)
            (0 until array.length()).mapNotNull { index ->
                val item = array.optJSONObject(index) ?: return@mapNotNull null
                RecycleBinItem(
                    id = item.optString("id"),
                    name = item.optString("name"),
                    originalPath = item.optString("originalPath"),
                    binPath = item.optString("binPath"),
                    size = item.optLong("size"),
                    isDirectory = item.optBoolean("isDirectory", false),
                    deletedAt = item.optLong("deletedAt"),
                    pending = item.optBoolean("pending", false)
                )
            }.filter { it.id.isNotBlank() && it.binPath.isNotBlank() }
        } catch (_: Exception) {
            emptyList()
        }
        // Reconcile pending metadata (crash/kill mid-move): bin copy present
        // -> the move effectively happened, promote it; bin copy absent but
        // original still present -> move never happened, drop the pending
        // entry; both absent -> nothing recoverable, drop it.
        var changed = false
        val reconciled = parsed.mapNotNull { item ->
            when {
                !item.pending -> item
                File(item.binPath).exists() -> { changed = true; item.copy(pending = false) }
                else -> { changed = true; null }
            }
        }
        // Prune metadata whose bin file is really gone (e.g. cleared by a
        // storage cleaner) so the list never promises a restore it cannot do.
        val alive = reconciled.filter { File(it.binPath).exists() }
        if (alive.size != reconciled.size) changed = true
        // Recover orphans: bin subfolders with content but no metadata
        // (e.g. metadata save failed after the move). They are listed so
        // the file is never silently stranded; original folder is unknown,
        // so restore falls back to Download (see restore()).
        val knownContainers = alive.mapNotNull { File(it.binPath).parentFile?.name }.toSet()
        val recovered = mutableListOf<RecycleBinItem>()
        runCatching {
            binDir(context).listFiles()?.forEach { container ->
                if (!container.isDirectory || container.name in knownContainers) return@forEach
                val children = container.listFiles()?.filter { it.name != ".nomedia" }.orEmpty()
                if (children.isEmpty()) {
                    runCatching { container.delete() }
                    return@forEach
                }
                children.forEach { child ->
                    recovered.add(RecycleBinItem(
                        id = container.name + "-" + child.name.hashCode(),
                        name = child.name,
                        originalPath = "",
                        binPath = child.absolutePath,
                        size = recursiveSize(child),
                        isDirectory = child.isDirectory,
                        deletedAt = container.lastModified().takeIf { it > 0L }
                            ?: System.currentTimeMillis()
                    ))
                }
            }
        }
        if (recovered.isNotEmpty()) changed = true
        val all = alive + recovered
        if (changed) saveAll(context, all)
        return all.sortedByDescending { it.deletedAt }
    }

    fun totalSize(context: Context): Long = items(context).sumOf { it.size.coerceAtLeast(0L) }

    @Synchronized
    private fun saveAll(context: Context, items: List<RecycleBinItem>): Boolean {
        val array = JSONArray()
        items.forEach { item ->
            array.put(JSONObject().apply {
                put("id", item.id)
                put("name", item.name)
                put("originalPath", item.originalPath)
                put("binPath", item.binPath)
                put("size", item.size)
                put("isDirectory", item.isDirectory)
                put("deletedAt", item.deletedAt)
                put("pending", item.pending)
            })
        }
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_ITEMS, array.toString()).commit()
    }

    /** Real filesystem path for internal-storage items, else null. */
    fun originalPathFor(uri: Uri): String? = when (uri.scheme) {
        "file" -> uri.path?.takeIf { isInternalPath(it) }
        "content" -> {
            val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
            if (documentId != null && documentId.startsWith("primary:", ignoreCase = true)) {
                val relative = documentId.substringAfter(':').trim('/')
                if (relative.isBlank()) null else "/storage/emulated/0/$relative"
            } else null
        }
        else -> null
    }

    private fun isInternalPath(path: String): Boolean {
        val normalized = path.replace('\\', '/')
        return normalized.startsWith("/storage/emulated/0/") ||
            normalized.startsWith("/storage/self/primary/")
    }

    /**
     * True only for phone internal storage. USB/SD and protected locations
     * return false and must be deleted permanently with a clear warning.
     */
    fun isRecyclable(uri: Uri): Boolean {
        val path = originalPathFor(uri) ?: return false
        return !InternalStoragePolicy.isProtectedPath(path)
    }

    /**
     * Move one internal-storage item into the bin. Returns true only when
     * the item is safely in the bin AND gone from its original location.
     */
    @Synchronized
    fun moveToBin(context: Context, doc: DocumentFile): Boolean {
        val originalPath = originalPathFor(doc.uri) ?: return false
        if (InternalStoragePolicy.isProtectedPath(originalPath)) return false
        val name = doc.name?.takeIf { it.isNotBlank() } ?: File(originalPath).name
        if (name.isBlank() || name.contains('/') || name.contains('\\')) return false
        val id = UUID.randomUUID().toString()
        val container = File(binDir(context), id)
        if (!container.mkdirs()) return false
        val binFile = File(container, name)
        val sourceFile = File(originalPath)
        val isDirectory = doc.isDirectory || sourceFile.isDirectory
        val size = when {
            sourceFile.exists() -> recursiveSize(sourceFile)
            isDirectory -> recursiveDocumentSize(doc)
            else -> runCatching { doc.length() }.getOrDefault(0L).coerceAtLeast(0L)
        }
        val existingItems = items(context)
        val item = RecycleBinItem(
            id = id, name = name, originalPath = originalPath,
            binPath = binFile.absolutePath, size = size,
            isDirectory = isDirectory, deletedAt = System.currentTimeMillis()
        )
        // Pending metadata is persisted BEFORE anything moves, so a crash
        // or kill mid-move is reconciled on next open (promoted if the bin
        // copy exists, dropped if the original is still in place) instead
        // of orphaning the only copy inside the bin.
        if (!saveAll(context, existingItems + item.copy(pending = true))) {
            deleteRecursively(container)
            return false
        }
        fun originalStillThere(): Boolean =
            sourceFile.exists() || runCatching { doc.exists() }.getOrDefault(false)
        fun abandonPending() {
            // Only ever delete the bin container when the original is
            // verified still present; otherwise the bin copy may be the
            // only copy and must be kept (pending metadata reconciles it).
            if (originalStillThere()) {
                deleteRecursively(container)
                saveAll(context, existingItems)
            }
        }
        var moved = false
        // Fast path: same-volume rename (no copy, instant even for videos).
        if (sourceFile.exists()) {
            moved = runCatching { sourceFile.renameTo(binFile) }.getOrDefault(false) &&
                binFile.exists() && !sourceFile.exists()
        }
        if (!moved && binFile.exists() && !originalStillThere()) {
            // Rename actually happened but reported failure: bin copy is
            // the only copy — treat as moved, never roll back by deleting.
            moved = true
        }
        if (!moved) {
            // SAF-only access: copy into the bin with verification, then
            // delete the original. Any failure removes the bin copy again
            // ONLY while the original is verified still present.
            val copied = runCatching {
                if (isDirectory) copyDocumentTree(context, doc, binFile)
                else copyDocumentFile(context, doc, binFile)
            }.getOrDefault(false)
            if (!copied || !binFile.exists()) {
                abandonPending()
                return false
            }
            val originalDeleted = runCatching { doc.exists() && doc.delete() }
                .getOrDefault(false) || !originalStillThere()
            if (!originalDeleted) {
                abandonPending()
                return false
            }
            moved = true
        }
        if (!saveAll(context, existingItems + item)) {
            // Final metadata save failed. Try to put the file back, and
            // delete the container ONLY if the rename-back is verified
            // (original present, bin copy gone). Otherwise keep the bin
            // copy — pending metadata / orphan reconciliation will list
            // it — rather than deleting the only copy.
            val renamedBack = runCatching { binFile.renameTo(sourceFile) }
                .getOrDefault(false) && sourceFile.exists() && !binFile.exists()
            if (renamedBack) {
                deleteRecursively(container)
                saveAll(context, existingItems)
            }
            return false
        }
        scanMedia(context, originalPath)
        return true
    }

    /**
     * Restore to the original folder. A name clash never overwrites: it
     * returns [RestoreOutcome.CONFLICT] so the UI can ask (keep both/cancel).
     */
    @Synchronized
    fun restore(context: Context, item: RecycleBinItem, keepBoth: Boolean = false): RestoreOutcome {
        val binFile = File(item.binPath)
        if (!binFile.exists()) {
            saveAll(context, items(context).filterNot { it.id == item.id })
            return RestoreOutcome.FAILED
        }
        // Recovered orphans have no known original folder: restore into
        // Download rather than guessing a fabricated original path.
        val original = if (item.originalPath.isBlank()) {
            File("/storage/emulated/0/Download", item.name)
        } else File(item.originalPath)
        val parent = original.parentFile ?: return RestoreOutcome.FAILED
        if (!parent.exists() && !parent.mkdirs()) return RestoreOutcome.FAILED
        val target = when {
            !original.exists() -> original
            keepBoth -> uniqueSibling(original)
            else -> return RestoreOutcome.CONFLICT
        }
        var restored = runCatching { binFile.renameTo(target) }.getOrDefault(false) &&
            target.exists() && !binFile.exists()
        var binRetained = false
        if (!restored && target.exists() && !binFile.exists()) {
            // Rename happened but reported failure.
            restored = true
        }
        if (!restored) {
            val copied = runCatching { copyFileTree(binFile, target) }.getOrDefault(false)
            if (!copied || !target.exists() ||
                (!item.isDirectory && item.size > 0L && target.length() != item.size)
            ) {
                // Delete the partial target only while the bin copy (the
                // verified source) still exists.
                if (binFile.exists()) deleteRecursively(target)
                return RestoreOutcome.FAILED
            }
            deleteRecursively(binFile)
            if (binFile.exists()) {
                // Restore itself succeeded; only bin cleanup failed. That
                // is a SUCCESS with a note, not a failure — the file is
                // back. Metadata is kept so the retained bin copy stays
                // visible/manageable instead of becoming an orphan.
                binRetained = true
            }
            restored = true
        }
        if (!binRetained) {
            // Only remove the container when empty: a recovered orphan
            // container may hold sibling items.
            binFile.parentFile?.let { container ->
                if (container.listFiles().isNullOrEmpty()) deleteRecursively(container)
            }
            saveAll(context, items(context).filterNot { it.id == item.id })
        }
        scanMedia(context, target.absolutePath)
        return if (binRetained) RestoreOutcome.SUCCESS_WITH_NOTE else RestoreOutcome.SUCCESS
    }

    /** Permanent delete of one bin item, verified gone before reporting. */
    @Synchronized
    fun deleteForever(context: Context, item: RecycleBinItem): Boolean {
        val binFile = File(item.binPath)
        deleteRecursively(binFile)
        binFile.parentFile?.let { container ->
            if (container.listFiles().isNullOrEmpty()) deleteRecursively(container)
        }
        if (binFile.exists()) return false
        saveAll(context, items(context).filterNot { it.id == item.id })
        return true
    }

    /** Returns (deleted, failed) counts from actual verification. */
    @Synchronized
    fun emptyBin(context: Context): Pair<Int, Int> {
        var deleted = 0
        var failed = 0
        items(context).forEach { item ->
            if (deleteForever(context, item)) deleted++ else failed++
        }
        return deleted to failed
    }

    fun autoDeleteDays(context: Context): Int =
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE)
            .getInt(KEY_AUTO_DELETE_DAYS, 0)

    fun setAutoDeleteDays(context: Context, days: Int) {
        context.getSharedPreferences(SETTINGS_PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_AUTO_DELETE_DAYS, days).apply()
    }

    /** Delete bin items older than the user's setting. Off (0) by default. */
    @Synchronized
    fun autoCleanup(context: Context): Int {
        val days = autoDeleteDays(context)
        if (days <= 0) return 0
        val cutoff = System.currentTimeMillis() - days.toLong() * 24L * 60L * 60L * 1000L
        var removed = 0
        items(context).filter { it.deletedAt in 1L until cutoff }.forEach { item ->
            if (deleteForever(context, item)) removed++
        }
        return removed
    }

    private fun uniqueSibling(original: File): File {
        val name = original.name
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0 && !original.isDirectory) name.substring(0, dot) else name
        val extension = if (dot > 0 && !original.isDirectory) name.substring(dot) else ""
        var counter = 1
        var candidate: File
        do {
            candidate = File(original.parentFile, "$stem ($counter)$extension")
            counter++
        } while (candidate.exists())
        return candidate
    }

    private fun recursiveSize(file: File): Long {
        if (!file.isDirectory) return file.length().coerceAtLeast(0L)
        return file.listFiles()?.sumOf { recursiveSize(it) } ?: 0L
    }

    private fun recursiveDocumentSize(doc: DocumentFile): Long {
        if (!doc.isDirectory) return runCatching { doc.length() }.getOrDefault(0L).coerceAtLeast(0L)
        return runCatching { doc.listFiles().sumOf { recursiveDocumentSize(it) } }
            .getOrDefault(0L)
    }

    private fun copyDocumentFile(context: Context, doc: DocumentFile, target: File): Boolean {
        val expected = runCatching { doc.length() }.getOrDefault(-1L)
        var copied = 0L
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val input = context.contentResolver.openInputStream(doc.uri) ?: return false
        input.use { stream ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                    digest.update(buffer, 0, count)
                    copied += count
                }
                output.flush()
            }
        }
        if (!target.exists() || target.length() != copied) return false
        if (expected > 0L) return copied == expected
        // Unknown source size: size alone proves nothing, so verify the
        // bin copy by SHA-256 read-back before the original may be deleted.
        // (A genuinely empty file has copied == 0 and an empty-file digest.)
        val readBack = java.security.MessageDigest.getInstance("SHA-256")
        var readBytes = 0L
        target.inputStream().use { stream ->
            val buffer = ByteArray(1024 * 1024)
            while (true) {
                val count = stream.read(buffer)
                if (count < 0) break
                readBack.update(buffer, 0, count)
                readBytes += count
            }
        }
        return readBytes == copied &&
            java.security.MessageDigest.isEqual(digest.digest(), readBack.digest())
    }

    private fun copyDocumentTree(context: Context, doc: DocumentFile, targetDir: File): Boolean {
        if (!targetDir.exists() && !targetDir.mkdirs()) return false
        val children = runCatching { doc.listFiles() }.getOrNull() ?: return false
        // Duplicate child names would silently overwrite each other in the
        // bin copy: fail the whole move instead of losing a file.
        val seenNames = HashSet<String>()
        for (child in children) {
            val childName = child.name?.takeIf { it.isNotBlank() } ?: return false
            if (!seenNames.add(childName.lowercase())) return false
            if (childName.contains('/') || childName.contains('\\')) return false
            val childTarget = File(targetDir, childName)
            val ok = if (child.isDirectory) copyDocumentTree(context, child, childTarget)
                else copyDocumentFile(context, child, childTarget)
            if (!ok) return false
        }
        return true
    }

    private fun copyFileTree(source: File, target: File): Boolean {
        if (source.isDirectory) {
            if (!target.exists() && !target.mkdirs()) return false
            val children = source.listFiles() ?: return false
            return children.all { copyFileTree(it, File(target, it.name)) }
        }
        source.inputStream().use { input ->
            FileOutputStream(target).use { output ->
                input.copyTo(output, 1024 * 1024)
                output.flush()
            }
        }
        return target.exists() && target.length() == source.length()
    }

    private fun deleteRecursively(file: File) {
        if (!file.exists()) return
        if (file.isDirectory) file.listFiles()?.forEach { deleteRecursively(it) }
        runCatching { file.delete() }
    }

    private fun scanMedia(context: Context, path: String) {
        runCatching {
            MediaScannerConnection.scanFile(context, arrayOf(path), null, null)
        }
    }
}

internal fun binFormatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do {
        value /= 1024.0
        index++
    } while (value >= 1024 && index < units.lastIndex)
    return String.format(Locale.US, "%.1f %s", value, units[index])
}

internal fun binFriendlyLocation(originalPath: String): String {
    if (originalPath.isBlank()) return "Unknown original folder — restores to Download • မူရင်းနေရာ မသိပါ"
    val parent = File(originalPath).parent ?: originalPath
    return parent
        .replace("/storage/emulated/0", "Phone Storage")
        .replace("/storage/self/primary", "Phone Storage")
}

@Composable
internal fun RecycleBinScreen(
    modifier: Modifier = Modifier,
    onMessage: (String) -> Unit = {}
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var binItems by remember { mutableStateOf<List<RecycleBinItem>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var deleteForeverItem by remember { mutableStateOf<RecycleBinItem?>(null) }
    var confirmEmpty by remember { mutableStateOf(false) }
    var conflictItem by remember { mutableStateOf<RecycleBinItem?>(null) }
    val dateFormat = remember { SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.US) }

    fun refresh() {
        scope.launch {
            binItems = withContext(Dispatchers.IO) { RecycleBin.items(context) }
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { RecycleBin.autoCleanup(context) }
        refresh()
    }

    fun restore(item: RecycleBinItem, keepBoth: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                RecycleBin.restore(context, item, keepBoth)
            }
            busy = false
            when (outcome) {
                RestoreOutcome.SUCCESS ->
                    onMessage("Restored ${item.name} • ပြန်ထားပြီးပါပြီ")
                RestoreOutcome.SUCCESS_WITH_NOTE ->
                    onMessage("Restored ${item.name}, but its Recycle Bin copy could not be removed and is still listed. • ပြန်ထားပြီးပါပြီ၊ Bin copy ကျန်နေသေးသည်။")
                RestoreOutcome.CONFLICT -> conflictItem = item
                RestoreOutcome.FAILED ->
                    onMessage("Restore failed for ${item.name}. It is still in the Recycle Bin. • ပြန်ထား၍ မရပါ၊ Bin ထဲမှာ ရှိသေးသည်။")
            }
            refresh()
        }
    }

    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        ElevatedCard(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface),
            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp)
        ) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(48.dp)) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(27.dp))
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Recycle Bin • အမှိုက်ပုံး", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "ဖျက်ထားတာတွေ ပြန်ယူလို့ရသည် • Restore deleted phone files",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    "${binItems.size} item(s) • ${binFormatBytes(binItems.sumOf { it.size.coerceAtLeast(0L) })}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold
                )
                val autoDays = RecycleBin.autoDeleteDays(context)
                Text(
                    if (autoDays > 0) {
                        "Auto-delete after $autoDays days is ON (Settings). • $autoDays ရက်ကျော်ရင် အလိုအလျောက် ဖျက်မည်။"
                    } else {
                        "Auto-delete is OFF. Items stay until you delete them. • အလိုအလျောက် မဖျက်ပါ။"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    "USB/SD deletes are permanent and never enter this bin. • Stick က ဖျက်တာတွေ ဒီထဲ မဝင်ပါ၊ အပြီးဖျက်သည်။",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (binItems.isNotEmpty()) {
                    OutlinedButton(
                        onClick = { confirmEmpty = true },
                        enabled = !busy,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Icon(Icons.Default.DeleteForever, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Empty bin • အကုန်ဖျက်ရန်")
                    }
                }
            }
        }

        if (loading) {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    CircularProgressIndicator()
                    Text("Loading Recycle Bin… • ဖွင့်နေသည်…", style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else if (binItems.isEmpty()) {
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Column(
                    Modifier.fillMaxWidth().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                    Text("Recycle Bin is empty • ဘာမှ မရှိပါ", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Files you delete from phone storage appear here so you can restore them.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(binItems, key = { it.id }) { item ->
                    ElevatedCard(
                        Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
                    ) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (item.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(24.dp)
                                )
                                Spacer(Modifier.width(10.dp))
                                Text(
                                    item.name,
                                    Modifier.weight(1f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(binFormatBytes(item.size), style = MaterialTheme.typography.labelMedium)
                            }
                            Text(
                                "From: ${binFriendlyLocation(item.originalPath)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                "Deleted: ${dateFormat.format(Date(item.deletedAt))}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { restore(item, keepBoth = false) },
                                    enabled = !busy
                                ) {
                                    Icon(Icons.Default.Restore, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Restore • ပြန်ထားရန်")
                                }
                                OutlinedButton(
                                    onClick = { deleteForeverItem = item },
                                    enabled = !busy
                                ) {
                                    Icon(Icons.Default.DeleteForever, null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Delete forever • အပြီးဖျက်")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    deleteForeverItem?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteForeverItem = null },
            title = { Text("Delete forever? • အပြီးဖျက်မလား") },
            text = {
                Text(
                    "\"${item.name}\" (${binFormatBytes(item.size)}) will be permanently deleted. This cannot be undone.\n" +
                        "အပြီးဖျက်မည်၊ ပြန်ယူ၍ မရပါ။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteForeverItem = null
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            RecycleBin.deleteForever(context, item)
                        }
                        busy = false
                        onMessage(
                            if (ok) "Deleted forever: ${item.name} • အပြီးဖျက်ပြီးပါပြီ"
                            else "Could not delete ${item.name}; it is still in the bin."
                        )
                        refresh()
                    }
                }) { Text("Delete forever", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteForeverItem = null }) { Text("Cancel") }
            }
        )
    }

    if (confirmEmpty) {
        AlertDialog(
            onDismissRequest = { confirmEmpty = false },
            title = { Text("Empty Recycle Bin? • အကုန်ဖျက်မလား") },
            text = {
                Text(
                    "All ${binItems.size} item(s) (${binFormatBytes(binItems.sumOf { it.size.coerceAtLeast(0L) })}) " +
                        "will be permanently deleted. This cannot be undone.\nအကုန် အပြီးဖျက်မည်၊ ပြန်ယူ၍ မရပါ။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmEmpty = false
                    if (busy) return@TextButton
                    busy = true
                    scope.launch {
                        val (deleted, failed) = withContext(Dispatchers.IO) {
                            RecycleBin.emptyBin(context)
                        }
                        busy = false
                        onMessage(
                            "Recycle Bin emptied: $deleted deleted" +
                                if (failed > 0) " • $failed could not be deleted" else ""
                        )
                        refresh()
                    }
                }) { Text("Empty bin", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { confirmEmpty = false }) { Text("Cancel") }
            }
        )
    }

    conflictItem?.let { item ->
        AlertDialog(
            onDismissRequest = { conflictItem = null },
            title = { Text("Name already exists • နာမည်တူ ရှိနေသည်") },
            text = {
                Text(
                    "A file or folder named \"${item.name}\" already exists in " +
                        "${binFriendlyLocation(item.originalPath)}. Keep both? The restored item " +
                        "will be renamed like \"${item.name} (1)\". Nothing will be overwritten.\n" +
                        "နှစ်ခုလုံး ထားမလား။ ရှိပြီးသားကို လုံးဝ မဖုံးပါ။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    conflictItem = null
                    restore(item, keepBoth = true)
                }) { Text("Keep both • နှစ်ခုလုံးထား") }
            },
            dismissButton = {
                TextButton(onClick = { conflictItem = null }) { Text("Cancel") }
            }
        )
    }
}
