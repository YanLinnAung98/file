package com.profilemanager

import android.app.Activity
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports hub: every file this app exports lives under a "Pro File Manager"
 * folder in shared storage, one subfolder per feature, so the user can find
 * exports inside the app (top of Home) and outside it (Gallery / Files).
 *
 * Frame captures go to Pictures (Gallery-visible); everything else goes to
 * Download. The hub reads them back through MediaStore, so it works with or
 * without all-files access for files this app created.
 */
internal object ExportFolders {
    const val FRAME_CAPTURES = "Frame Captures"
    const val CONVERTED_IMAGES = "Converted Images"
    const val CONVERTED_AUDIO = "Converted Audio"
    const val CONVERTED_VIDEOS = "Converted Videos"
    const val PDF_EXPORTS = "PDF Exports"
    const val ARCHIVES = "Archives"
    const val RECEIVED_FILES = "Received Files"
    // Text-editor "Save to Exports" copies land here
    // (Download/Pro File Manager/Documents).
    const val DOCUMENTS = "Documents"

    /** MediaStore RELATIVE_PATH for a category. */
    fun relativePath(category: String): String =
        if (category == FRAME_CAPTURES) "Pictures/Pro File Manager/$FRAME_CAPTURES"
        else "Download/Pro File Manager/$category"

    /** Human-readable location shown to the user. */
    fun displayPath(category: String): String = when (category) {
        FRAME_CAPTURES -> "Pictures / Pro File Manager / $FRAME_CAPTURES"
        // Legacy converter exports really live in the old single folder.
        "Converted (earlier)" -> "Download / Pro File Manager / Converted"
        "Other exports" -> "Pro File Manager (top folder)"
        else -> "Download / Pro File Manager / $category"
    }

    fun categoryForMime(mime: String): String = when {
        mime.startsWith("image/") -> CONVERTED_IMAGES
        mime.startsWith("audio/") -> CONVERTED_AUDIO
        mime.startsWith("video/") -> CONVERTED_VIDEOS
        mime == "application/pdf" -> PDF_EXPORTS
        mime.contains("zip") || mime.contains("archive") -> ARCHIVES
        mime.startsWith("text/") || mime == "application/json" || mime == "application/xml" -> DOCUMENTS
        else -> "Converted Files"
    }

    val known: List<Pair<String, ImageVector>> = listOf(
        FRAME_CAPTURES to Icons.Default.PhotoCamera,
        CONVERTED_IMAGES to Icons.Default.Image,
        CONVERTED_AUDIO to Icons.Default.AudioFile,
        CONVERTED_VIDEOS to Icons.Default.Movie,
        PDF_EXPORTS to Icons.Default.PictureAsPdf,
        ARCHIVES to Icons.Default.FolderZip,
        DOCUMENTS to Icons.Default.Description,
        RECEIVED_FILES to Icons.Default.Download
    )

    fun iconFor(category: String): ImageVector =
        known.firstOrNull { it.first == category }?.second ?: Icons.Default.Download
}

internal data class ExportFile(
    val uri: Uri,
    val name: String,
    val size: Long,
    val modified: Long,
    val mime: String?,
    val category: String
)

/** Null on failure (query/provider error) — never confused with empty. */
internal suspend fun loadExportFiles(context: Context): List<ExportFile>? = withContext(Dispatchers.IO) {
    runCatching {
        val collection = MediaStore.Files.getContentUri("external")
        val hasRelativePath = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val columns = mutableListOf(
            MediaStore.Files.FileColumns._ID,
            MediaStore.Files.FileColumns.DISPLAY_NAME,
            MediaStore.Files.FileColumns.SIZE,
            MediaStore.Files.FileColumns.DATE_MODIFIED,
            MediaStore.Files.FileColumns.MIME_TYPE
        )
        if (hasRelativePath) columns.add(MediaStore.MediaColumns.RELATIVE_PATH)
        else columns.add(MediaStore.Files.FileColumns.DATA)
        val selection: String
        val args: Array<String>
        if (hasRelativePath) {
            selection = "(${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? OR ${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?)"
            args = arrayOf("Download/Pro File Manager/%", "Pictures/Pro File Manager/%")
        } else {
            selection = "${MediaStore.Files.FileColumns.DATA} LIKE ?"
            args = arrayOf("%/Pro File Manager/%")
        }
        val found = mutableListOf<ExportFile>()
        context.contentResolver.query(
            collection, columns.toTypedArray(), selection, args,
            "${MediaStore.Files.FileColumns.DATE_MODIFIED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
            val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
            val pathCol = cursor.getColumnIndex(
                if (hasRelativePath) MediaStore.MediaColumns.RELATIVE_PATH else MediaStore.Files.FileColumns.DATA
            )
            while (cursor.moveToNext() && found.size < 3000) {
                val name = cursor.getString(nameCol) ?: continue
                val rawPath = if (pathCol >= 0) cursor.getString(pathCol).orEmpty() else ""
                val category = exportCategoryFromPath(rawPath, isDirectoryPath = hasRelativePath) ?: continue
                found.add(
                    ExportFile(
                        uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol)),
                        name = name,
                        size = if (cursor.isNull(sizeCol)) 0L else cursor.getLong(sizeCol).coerceAtLeast(0L),
                        modified = if (cursor.isNull(modifiedCol)) 0L else cursor.getLong(modifiedCol) * 1000L,
                        mime = if (cursor.isNull(mimeCol)) null else cursor.getString(mimeCol),
                        category = category
                    )
                )
            }
        }
        found
    }.getOrNull()
}

/** "Download/Pro File Manager/Converted Images/" -> "Converted Images". */
internal fun exportCategoryFromPath(rawPath: String, isDirectoryPath: Boolean = true): String? {
    val allSegments = rawPath.trim('/').split('/').filter { it.isNotBlank() }
    // Pre-Q DATA paths include the file name; RELATIVE_PATH is the folder only.
    val segments = if (isDirectoryPath) allSegments else allSegments.dropLast(1)
    val marker = segments.indexOf("Pro File Manager")
    if (marker < 0) return null
    val next = segments.getOrNull(marker + 1)
    return when {
        // Older frame captures were saved straight into Pictures/Pro File Manager.
        // A file directly in Download/Pro File Manager is NOT a frame capture.
        next == null ->
            if (segments.getOrNull(marker - 1).equals("Pictures", ignoreCase = true)) {
                ExportFolders.FRAME_CAPTURES
            } else {
                "Other exports"
            }
        // Older converter exports all went into one "Converted" folder.
        next == "Converted" -> "Converted (earlier)"
        else -> next
    }
}

/**
 * A folder drawn with layered shapes, gradients and a soft shadow so it
 * reads as a 3D folder, not a flat icon. Used for the Exports hub entry.
 */
@Composable
internal fun Folder3DIcon(modifier: Modifier = Modifier, badge: ImageVector? = null, size: Dp = 56.dp) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width
            val h = this.size.height
            // Soft ground shadow.
            drawOval(
                color = Color.Black.copy(alpha = 0.18f),
                topLeft = Offset(w * 0.08f, h * 0.84f),
                size = Size(w * 0.84f, h * 0.12f)
            )
            // Back panel with tab (darker, offset up-left for depth).
            val backPath = Path().apply {
                moveTo(w * 0.06f, h * 0.30f)
                lineTo(w * 0.06f, h * 0.22f)
                quadraticBezierTo(w * 0.06f, h * 0.15f, w * 0.13f, h * 0.15f)
                lineTo(w * 0.38f, h * 0.15f)
                lineTo(w * 0.47f, h * 0.24f)
                lineTo(w * 0.87f, h * 0.24f)
                quadraticBezierTo(w * 0.94f, h * 0.24f, w * 0.94f, h * 0.31f)
                lineTo(w * 0.94f, h * 0.80f)
                quadraticBezierTo(w * 0.94f, h * 0.87f, w * 0.87f, h * 0.87f)
                lineTo(w * 0.13f, h * 0.87f)
                quadraticBezierTo(w * 0.06f, h * 0.87f, w * 0.06f, h * 0.80f)
                close()
            }
            drawPath(
                backPath,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF2F6FD0), Color(0xFF1D4E9E)),
                    startY = h * 0.15f, endY = h * 0.87f
                )
            )
            // Paper sheet peeking out of the folder.
            drawRoundRect(
                color = Color(0xFFF4F8FF),
                topLeft = Offset(w * 0.16f, h * 0.20f),
                size = Size(w * 0.68f, h * 0.30f),
                cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
            )
            // Front panel (lighter, slight trapezoid for perspective).
            val frontPath = Path().apply {
                moveTo(w * 0.03f, h * 0.38f)
                quadraticBezierTo(w * 0.03f, h * 0.31f, w * 0.10f, h * 0.31f)
                lineTo(w * 0.90f, h * 0.31f)
                quadraticBezierTo(w * 0.97f, h * 0.31f, w * 0.97f, h * 0.38f)
                lineTo(w * 0.93f, h * 0.83f)
                quadraticBezierTo(w * 0.92f, h * 0.90f, w * 0.85f, h * 0.90f)
                lineTo(w * 0.15f, h * 0.90f)
                quadraticBezierTo(w * 0.08f, h * 0.90f, w * 0.07f, h * 0.83f)
                close()
            }
            drawPath(
                frontPath,
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF6FB1F5), Color(0xFF2E7DE0)),
                    startY = h * 0.31f, endY = h * 0.90f
                )
            )
            // Top highlight edge.
            drawLine(
                color = Color.White.copy(alpha = 0.55f),
                start = Offset(w * 0.10f, h * 0.335f),
                end = Offset(w * 0.90f, h * 0.335f),
                strokeWidth = h * 0.018f
            )
            // Front outline for definition on light backgrounds.
            drawPath(frontPath, color = Color(0xFF1D4E9E).copy(alpha = 0.35f), style = Stroke(width = h * 0.012f))
        }
        if (badge != null) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).size(size * 0.42f),
                shape = RoundedCornerShape(percent = 32),
                color = MaterialTheme.colorScheme.primary,
                shadowElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(badge, contentDescription = null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(size * 0.26f))
                }
            }
        }
    }
}

@Composable
internal fun ExportsHubScreen(
    modifier: Modifier = Modifier,
    onOpenFile: (Uri, String, Long, String?) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var files by remember { mutableStateOf<List<ExportFile>?>(null) }
    var loadError by remember { mutableStateOf(false) }
    var openCategory by remember { mutableStateOf<String?>(null) }
    var deleteTarget by remember { mutableStateOf<ExportFile?>(null) }
    var refreshToken by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(refreshToken) {
        loading = true
        val result = loadExportFiles(context)
        if (result != null) {
            files = result
            loadError = false
        } else {
            // Keep any previously loaded list visible behind the error.
            loadError = true
        }
        loading = false
    }

    // (11) Exports can appear/change while this screen is covered or the
    // app is backgrounded (converter, share targets, Files app): refresh
    // whenever the screen resumes.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                refreshToken++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // (13) Delete consent (API 30+ MediaStore.createDeleteRequest): when a
    // direct delete is refused (e.g. file not owned by this app), the
    // system asks the user instead of the delete just failing.
    var consentDeleteName by remember { mutableStateOf<String?>(null) }
    val deleteConsentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val name = consentDeleteName
        consentDeleteName = null
        android.widget.Toast.makeText(
            context,
            if (result.resultCode == Activity.RESULT_OK) {
                "Deleted ${name ?: "file"}"
            } else {
                "Not deleted — permission was not granted. • ခွင့်ပြုချက် မရသောကြောင့် မဖျက်ပါ။"
            },
            android.widget.Toast.LENGTH_SHORT
        ).show()
        refreshToken++
    }

    // Back from a category returns to the Exports list, not out of the tab.
    BackHandler(enabled = openCategory != null) { openCategory = null }

    val all = files
    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        if (openCategory == null) {
            Spacer(Modifier.height(14.dp))
            Card(
                Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Folder3DIcon(size = 72.dp)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text("Exports", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "Everything this app exports, in one place. Frame captures also appear in your Gallery.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (all != null) {
                            Text(
                                exportCountLabel(all.size) + " exported • " + exportSizeLabel(all.sumOf { it.size }) +
                                    if (all.size >= 3000) "\nShowing the newest 3,000 exports; older exports may not be listed." else "",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    IconButton(onClick = { refreshToken++ }, enabled = !loading) {
                        if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                        else Icon(Icons.Default.Refresh, contentDescription = "Refresh exports")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (loadError && all != null) {
                Card(
                    Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    )
                ) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.ErrorOutline, null,
                            tint = MaterialTheme.colorScheme.onErrorContainer
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Could not refresh exports — showing the last loaded list. • ပြန်ဖတ်၍မရပါ။",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { refreshToken++ }, enabled = !loading) {
                            Text("Retry • ပြန်ကြိုးစားရန်")
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
            }
            if (all == null && loadError && !loading) {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.ErrorOutline, null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        "Could not load exports. This is a loading failure, " +
                            "not an empty Exports hub.\nထုတ်ထားသောဖိုင်များ ဖတ်၍မရပါ။",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    TextButton(onClick = { refreshToken++ }) {
                        Text("Retry • ပြန်ကြိုးစားရန်")
                    }
                }
            } else if (all == null) {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    CircularProgressIndicator()
                    Text("Loading exports…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                val counts = all.groupingBy { it.category }.eachCount()
                val sizes = all.groupBy { it.category }.mapValues { entry -> entry.value.sumOf { it.size } }
                val categories = (ExportFolders.known.map { it.first } +
                    counts.keys.filter { key -> ExportFolders.known.none { it.first == key } }.sorted())
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(categories, key = { it }) { category ->
                        val count = counts[category] ?: 0
                        Card(
                            Modifier.fillMaxWidth().clickable { openCategory = category },
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            Row(
                                Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Folder3DIcon(badge = ExportFolders.iconFor(category), size = 52.dp)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        category,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (count == 0) MaterialTheme.colorScheme.onSurfaceVariant
                                        else MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        if (count == 0) "No files yet • ဖိုင်မရှိသေးပါ"
                                        else exportCountLabel(count) + " • " + exportSizeLabel(sizes[category] ?: 0L),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Text(
                                        ExportFolders.displayPath(category),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        } else {
            val category = openCategory!!
            val categoryFiles = (all ?: emptyList()).filter { it.category == category }
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { openCategory = null }) {
                    Icon(Icons.Default.ArrowBack, contentDescription = "Back to Exports")
                }
                Folder3DIcon(badge = ExportFolders.iconFor(category), size = 44.dp)
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(category, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        ExportFolders.displayPath(category),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        exportCountLabel(categoryFiles.size) + " • " + exportSizeLabel(categoryFiles.sumOf { it.size }) +
                            if ((all?.size ?: 0) >= 3000) " • newest 3,000 exports only" else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                IconButton(onClick = { refreshToken++ }, enabled = !loading) {
                    if (loading) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Default.Refresh, contentDescription = "Refresh exports")
                }
            }
            Spacer(Modifier.height(8.dp))
            if (categoryFiles.isEmpty() && loadError && all == null) {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        Icons.Default.ErrorOutline, null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(48.dp)
                    )
                    Text(
                        "Could not load exports.\nထုတ်ထားသောဖိုင်များ ဖတ်၍မရပါ။",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                    TextButton(onClick = { refreshToken++ }, enabled = !loading) {
                        Text("Retry • ပြန်ကြိုးစားရန်")
                    }
                }
            } else if (categoryFiles.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Folder3DIcon(badge = ExportFolders.iconFor(category), size = 64.dp)
                    Text(
                        "No files here yet • ဖိုင်မရှိသေးပါ\nExports from this feature will appear in this folder.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }
            } else {
                LazyColumn {
                    items(categoryFiles, key = { it.uri.toString() }) { file ->
                        var menuOpen by remember(file.uri) { mutableStateOf(false) }
                        Row(
                            Modifier.fillMaxWidth()
                                .clickable { onOpenFile(file.uri, file.name, file.size, file.mime) }
                                .padding(vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            ProFileIcon(fileName = file.name, mimeType = file.mime, size = 42.dp)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(file.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    exportFileMeta(file),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                IconButton(onClick = { menuOpen = true }) {
                                    Icon(Icons.Default.MoreVert, contentDescription = "File options")
                                }
                                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                                    DropdownMenuItem(
                                        text = { Text("Open") },
                                        onClick = { menuOpen = false; onOpenFile(file.uri, file.name, file.size, file.mime) }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Share") },
                                        leadingIcon = { Icon(Icons.Default.Share, null) },
                                        onClick = {
                                            menuOpen = false
                                            runCatching {
                                                val share = Intent(Intent.ACTION_SEND).apply {
                                                    type = file.mime ?: "*/*"
                                                    putExtra(Intent.EXTRA_STREAM, file.uri)
                                                    clipData = ClipData.newUri(context.contentResolver, file.name, file.uri)
                                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                }
                                                context.startActivity(Intent.createChooser(share, "Share ${file.name}"))
                                            }.onFailure {
                                                android.widget.Toast.makeText(context, "Share failed.", android.widget.Toast.LENGTH_SHORT).show()
                                            }
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Delete", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) },
                                        onClick = { menuOpen = false; deleteTarget = file }
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.4f))
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
            }
        }
    }

    deleteTarget?.let { file ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete exported file?") },
            text = { Text("\"${file.name}\" will be deleted from ${file.category}.", maxLines = 3, overflow = TextOverflow.Ellipsis) },
            confirmButton = {
                TextButton(onClick = {
                    deleteTarget = null
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            runCatching {
                                context.contentResolver.delete(file.uri, null, null) > 0
                            }.getOrDefault(false)
                        }
                        if (deleted) {
                            android.widget.Toast.makeText(
                                context, "Deleted ${file.name}",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                            refreshToken++
                        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                            // Refused (RecoverableSecurityException-style
                            // ownership block): ask the user via the
                            // system delete-consent dialog.
                            val launched = runCatching {
                                val request = MediaStore.createDeleteRequest(
                                    context.contentResolver, listOf(file.uri)
                                )
                                consentDeleteName = file.name
                                deleteConsentLauncher.launch(
                                    IntentSenderRequest.Builder(request.intentSender).build()
                                )
                            }.isSuccess
                            if (!launched) {
                                consentDeleteName = null
                                android.widget.Toast.makeText(
                                    context,
                                    "Could not delete — permission needed. " +
                                        "Delete it from the Files app. • ခွင့်ပြုချက် လိုအပ်သည်။",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                                refreshToken++
                            }
                        } else {
                            android.widget.Toast.makeText(
                                context,
                                "Could not delete — permission needed. " +
                                    "Delete it from the Files app. • ခွင့်ပြုချက် လိုအပ်သည်။",
                                android.widget.Toast.LENGTH_LONG
                            ).show()
                            refreshToken++
                        }
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleteTarget = null }) { Text("Cancel") } }
        )
    }
}

private fun exportCountLabel(count: Int): String = if (count == 1) "1 file" else "$count files"

private fun exportSizeLabel(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / 1024.0 / 1024.0 / 1024.0)
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / 1024.0 / 1024.0)
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

private fun exportFileMeta(file: ExportFile): String {
    val size = exportSizeLabel(file.size)
    val date = if (file.modified > 0L) {
        SimpleDateFormat("dd MMM yyyy • HH:mm", Locale.getDefault()).format(Date(file.modified))
    } else ""
    return if (date.isBlank()) size else "$size • $date"
}

/** A folder the user pinned to the top of Home. */
internal data class PinnedFolder(val uri: String, val name: String)

internal object PinnedFolderStore {
    private const val KEY = "pinned_folders_v1"

    fun load(context: Context): List<PinnedFolder> = runCatching {
        val raw = context.getSharedPreferences("file_manager_settings", Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return emptyList()
        val array = JSONArray(raw)
        (0 until array.length()).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val uri = item.optString("uri").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            PinnedFolder(uri, item.optString("name").ifBlank { "Folder" })
        }
    }.getOrDefault(emptyList())

    fun save(context: Context, pins: List<PinnedFolder>) {
        val array = JSONArray()
        pins.forEach { pin ->
            array.put(JSONObject().put("uri", pin.uri).put("name", pin.name))
        }
        context.getSharedPreferences("file_manager_settings", Context.MODE_PRIVATE)
            .edit().putString(KEY, array.toString()).apply()
    }

    /** Resolve a pinned folder; null when it no longer exists / is unreachable. */
    fun resolve(context: Context, pin: PinnedFolder): DocumentFile? = runCatching {
        val uri = Uri.parse(pin.uri)
        val doc = when (uri.scheme) {
            "file" -> uri.path?.let { DocumentFile.fromFile(File(it)) }
            "content" -> runCatching {
                // A pinned SAF subfolder URI is .../tree/<root>/document/<child>.
                // fromTreeUri alone would open the tree root, so rebuild a tree
                // URI whose document is the pinned child itself.
                val authority = uri.authority ?: return@runCatching null
                val documentId = runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                    ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
                    ?: return@runCatching null
                DocumentFile.fromTreeUri(
                    context,
                    DocumentsContract.buildTreeDocumentUri(authority, documentId)
                )
            }.getOrNull() ?: DocumentFile.fromSingleUri(context, uri)
            else -> null
        }
        doc?.takeIf { it.exists() && it.isDirectory }
    }.getOrNull()

    /**
     * Navigation stack for opening a pinned folder. For folders inside
     * internal storage the full chain from the storage root is rebuilt so
     * Up/back behaves normally; other folders open as their own root.
     */
    fun stackFor(folder: DocumentFile): Pair<DocumentFile, List<DocumentFile>> {
        val path = folder.uri.path
        if (folder.uri.scheme == "file" && path != null) {
            val storageRoot = Environment.getExternalStorageDirectory()
            val rootPath = storageRoot.absolutePath
            if (path == rootPath || path.startsWith("$rootPath/")) {
                val root = DocumentFile.fromFile(storageRoot)
                val relative = path.removePrefix(rootPath).trim('/')
                if (relative.isBlank()) return root to listOf(root)
                val stack = mutableListOf(root)
                var current = storageRoot
                relative.split('/').forEach { segment ->
                    current = File(current, segment)
                    stack.add(DocumentFile.fromFile(current))
                }
                return root to stack
            }
        }
        return folder to listOf(folder)
    }
}

@Composable
internal fun PinnedFolderRow(
    pin: PinnedFolder,
    exists: Boolean,
    onOpen: () -> Unit,
    onUnpin: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth().clickable(enabled = exists, onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Folder3DIcon(size = 46.dp)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        pin.name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = if (exists) MaterialTheme.colorScheme.onSurface
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Default.PushPin, contentDescription = "Pinned",
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    if (exists) "Pinned folder" else "Folder not found — it may have been moved or deleted",
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = if (exists) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error
                )
            }
            TextButton(onClick = onUnpin) { Text("Unpin") }
        }
    }
}
