package com.profilemanager

import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ThumbnailUtils
import android.os.CancellationSignal
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.content.ContentUris
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.content.Intent
import android.content.ClipData
import android.provider.Settings
import android.widget.MediaController
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.io.File
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject


/** Numeric-aware name order: file2 sorts before file10. */
private fun naturalNameCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val ca = a[i]
        val cb = b[j]
        if (ca.isDigit() && cb.isDigit()) {
            var iEnd = i
            while (iEnd < a.length && a[iEnd].isDigit()) iEnd++
            var jEnd = j
            while (jEnd < b.length && b[jEnd].isDigit()) jEnd++
            val numA = a.substring(i, iEnd).trimStart('0')
            val numB = b.substring(j, jEnd).trimStart('0')
            if (numA.length != numB.length) return numA.length - numB.length
            val byDigits = numA.compareTo(numB)
            if (byDigits != 0) return byDigits
            i = iEnd
            j = jEnd
        } else {
            val byChar = ca.lowercaseChar().compareTo(cb.lowercaseChar())
            if (byChar != 0) return byChar
            i++
            j++
        }
    }
    val byLength = (a.length - i) - (b.length - j)
    return if (byLength != 0) byLength else a.lowercase().compareTo(b.lowercase())
}

/** True when [candidate] is [ancestor] itself or a folder inside it. */
private fun uriIsSameOrDescendant(candidate: Uri, ancestor: Uri): Boolean {
    if (candidate == ancestor) return true
    if (candidate.scheme == "file" && ancestor.scheme == "file") {
        val candidatePath = candidate.path?.trimEnd('/').orEmpty()
        val ancestorPath = ancestor.path?.trimEnd('/').orEmpty()
        return ancestorPath.isNotEmpty() &&
            (candidatePath == ancestorPath || candidatePath.startsWith("$ancestorPath/"))
    }
    fun documentIdOf(uri: Uri): String? =
        runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
            ?: runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
    val candidateId = documentIdOf(candidate)?.trimEnd('/')
    val ancestorId = documentIdOf(ancestor)?.trimEnd('/')
    if (candidateId.isNullOrEmpty() || ancestorId.isNullOrEmpty()) return false
    return candidateId == ancestorId || candidateId.startsWith("$ancestorId/")
}

@Composable
private fun ConverterShortcutCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    ElevatedCard(
        modifier = modifier.clickable(onClick = onClick),
        colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)
    ) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f), modifier = Modifier.size(42.dp)) {
                Box(contentAlignment = Alignment.Center) { Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(23.dp)) }
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
            }
            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        }
    }
}

internal data class BrowserItem(val doc: DocumentFile, val isDirectory: Boolean, val size: Long, val modified: Long, val mimeType: String? = null) {
    val name: String get() = doc.name ?: "Unnamed"
}

private fun browserItemIcon(item: BrowserItem): Pair<ImageVector, Color> {
    val name = item.name.substringAfterLast('/').trim().lowercase()
    if (item.isDirectory) {
        return when (name) {
            "dcim", "camera" -> Icons.Default.CameraAlt to Color(0xFF16A085)
            "download", "downloads" -> Icons.Default.Download to Color(0xFF2878D0)
            "android" -> Icons.Default.Android to Color(0xFF3A9B62)
            "music", "audio", "ringtones", "podcasts" -> Icons.Default.MusicNote to Color(0xFFE39A32)
            "pictures", "picture", "photos", "images", "screenshots" -> Icons.Default.PhotoLibrary to Color(0xFF16A085)
            "movies", "videos" -> Icons.Default.Movie to Color(0xFF8E63CE)
            "documents", "document" -> Icons.Default.Description to Color(0xFF3977C5)
            "alarms" -> Icons.Default.Alarm to Color(0xFFD97736)
            "notifications" -> Icons.Default.Notifications to Color(0xFFB7791F)
            "podcasts" -> Icons.Default.Podcasts to Color(0xFF8B5CF6)
            "recordings", "record" -> Icons.Default.Mic to Color(0xFF0F9D8A)
            "whatsapp" -> Icons.Default.Chat to Color(0xFF229B62)
            else -> Icons.Default.FolderSpecial to Color(0xFF438BE8)
        }
    }
    val mime = (item.mimeType ?: item.doc.type).orEmpty().lowercase()
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        mime == "application/pdf" || ext == "pdf" -> Icons.Default.PictureAsPdf to Color(0xFFE15B64)
        mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "svg") -> Icons.Default.Image to Color(0xFF16A085)
        mime.startsWith("video/") || ext in setOf("mp4", "mkv", "mov", "avi", "webm", "3gp") -> Icons.Default.Movie to Color(0xFF8E63CE)
        mime.startsWith("audio/") || ext in setOf("mp3", "wav", "aac", "m4a", "flac", "ogg", "opus") -> Icons.Default.AudioFile to Color(0xFFE39A32)
        ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2") || mime.contains("zip") || mime.contains("archive") -> Icons.Default.FolderZip to Color(0xFF9A7B55)
        ext == "apk" || mime == "application/vnd.android.package-archive" -> Icons.Default.Android to Color(0xFF3A9B62)
        ext in setOf("doc", "docx", "odt", "rtf") || mime.contains("word") || mime.contains("document") -> Icons.Default.Description to Color(0xFF3977C5)
        ext in setOf("xls", "xlsx", "csv", "ods") || mime.contains("spreadsheet") || mime.contains("excel") -> Icons.Default.TableChart to Color(0xFF269B65)
        ext in setOf("ppt", "pptx", "odp") || mime.contains("presentation") || mime.contains("powerpoint") -> Icons.Default.Slideshow to Color(0xFFE17B37)
        ext in setOf("html", "htm", "js", "kt", "java", "py", "json", "xml", "css", "cpp", "c", "h") -> Icons.Default.Code to Color(0xFF64748B)
        ext in setOf("txt", "md", "log") || mime.startsWith("text/") -> Icons.Default.TextSnippet to Color(0xFF64748B)
        else -> Icons.Default.InsertDriveFile to Color(0xFF64748B)
    }
}

@Composable
private fun BrowserFolderGlyph(
    item: BrowserItem,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    pinned: Boolean = false,
    iconSize: androidx.compose.ui.unit.Dp? = null
) {
    val (symbol, symbolColor) = browserItemIcon(item)
    // Special folders (DCIM, Music, Downloads...) keep their glyph as the
    // badge; plain folders get the clean 3D folder, pinned ones the pin badge.
    val badge = if (symbol == Icons.Default.FolderSpecial) null else symbol
    ProFolderIcon(
        modifier = modifier,
        size = iconSize ?: if (compact) 46.dp else 62.dp,
        variant = if (pinned) ProFolderVariant.Pinned else ProFolderVariant.Normal,
        badge = badge,
        badgeColor = if (badge == null) null else symbolColor
    )
}


/** Professional sort & view sheet: sort field, order, folders-first, view style. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SortViewDialog(
    sortBy: String,
    onSortByChange: (String) -> Unit,
    sortAscending: Boolean,
    onSortAscendingChange: (Boolean) -> Unit,
    foldersFirst: Boolean,
    onFoldersFirstChange: (Boolean) -> Unit,
    viewStyle: String,
    onViewStyleChange: (String) -> Unit,
    showThumbnails: Boolean,
    onShowThumbnailsChange: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sort & view", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 560.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text("SORT BY", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                listOf(
                    "Name" to "Name",
                    "Modified" to "Date modified",
                    "Size" to "Size",
                    "Type" to "Type"
                ).forEach { (key, label) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onSortByChange(key) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = sortBy == key, onClick = { onSortByChange(key) })
                        Spacer(Modifier.width(6.dp))
                        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (sortBy == key) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(6.dp))
                Text("ORDER", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilterChip(
                        selected = sortAscending,
                        onClick = { onSortAscendingChange(true) },
                        label = { Text("Ascending \u2191") },
                        leadingIcon = if (sortAscending) ({ Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp)) }) else null
                    )
                    FilterChip(
                        selected = !sortAscending,
                        onClick = { onSortAscendingChange(false) },
                        label = { Text("Descending \u2193") },
                        leadingIcon = if (!sortAscending) ({ Icon(Icons.Default.Check, null, modifier = Modifier.size(16.dp)) }) else null
                    )
                }
                Row(
                    Modifier.fillMaxWidth().clickable { onFoldersFirstChange(!foldersFirst) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Folders first", style = MaterialTheme.typography.bodyMedium)
                        Text("Pinned folders always stay at the very top", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = foldersFirst, onCheckedChange = onFoldersFirstChange)
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Text("VIEW", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                listOf(
                    "List" to Icons.Default.ViewList,
                    "Small icons" to Icons.Default.GridView,
                    "Medium icons" to Icons.Default.ViewModule,
                    "Large icons" to Icons.Default.ViewComfy,
                    "Details" to Icons.Default.Description
                ).forEach { (style, icon) ->
                    Row(
                        Modifier.fillMaxWidth().clickable { onViewStyleChange(style) }.padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(icon, null, tint = if (viewStyle == style) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(style, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                        if (viewStyle == style) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                    }
                }
                Row(
                    Modifier.fillMaxWidth().clickable { onShowThumbnailsChange(!showThumbnails) }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Show thumbnails", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = showThumbnails, onCheckedChange = onShowThumbnailsChange)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } }
    )
}

/**
 * One File Console pane: rounded elevated card with a storage header and a
 * clear accent border on the active pane. Tapping the header activates it.
 */
@Composable
private fun ConsolePaneCard(
    title: String,
    subtitle: String,
    icon: ImageVector,
    active: Boolean,
    onActivate: () -> Unit,
    modifier: Modifier = Modifier,
    onEject: (() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = if (active) 4.dp else 1.dp,
        border = BorderStroke(
            if (active) 2.dp else 1.dp,
            if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
        )
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth()
                    .background(if (active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onActivate() }
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onEject != null) {
                    IconButton(onClick = onEject, modifier = Modifier.size(48.dp)) {
                        Icon(
                            Icons.Default.Eject,
                            contentDescription = "Safe eject / လုံခြုံစွာ ထုတ်ရန်",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (active) {
                    Surface(shape = RoundedCornerShape(percent = 50), color = MaterialTheme.colorScheme.primary) {
                        Text("ACTIVE", color = Color.White, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
        }
    }
}

private data class PaneState(val root: DocumentFile? = null, val stack: List<DocumentFile> = emptyList(), val items: List<BrowserItem> = emptyList(), val loading: Boolean = false)
private enum class Pane { SOURCE, PHONE }
private data class LayerShortcut(val pane: Pane, val folder: DocumentFile, val root: DocumentFile, val stack: List<DocumentFile>, val label: String, val backStack: List<List<DocumentFile>> = emptyList(), val forwardStack: List<List<DocumentFile>> = emptyList(), val isHome: Boolean = false)

/** One side-drawer destination. [badge] is only ever a truthful live count. */
private data class DrawerEntry(
    val label: String,
    val icon: ImageVector,
    val selected: Boolean,
    val badge: String? = null,
    /** Safe-eject action shown at the trailing edge (USB/SD entries only). */
    val onEject: (() -> Unit)? = null,
    val onClick: () -> Unit
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DrawerSection(title: String, entries: List<DrawerEntry>) {
    Text(
        title,
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 28.dp, end = 16.dp, top = 16.dp, bottom = 6.dp)
    )
    entries.forEach { entry ->
        val badgeText = entry.badge
        val ejectAction = entry.onEject
        NavigationDrawerItem(
            icon = { Icon(entry.icon, contentDescription = null) },
            label = { Text(entry.label, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            badge = when {
                ejectAction != null -> {
                    {
                        IconButton(onClick = ejectAction, modifier = Modifier.size(48.dp)) {
                            Icon(
                                Icons.Default.Eject,
                                contentDescription = "Safe eject / လုံခြုံစွာ ထုတ်ရန်",
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                badgeText != null -> {
                    { Badge { Text(badgeText) } }
                }
                else -> null
            },
            selected = entry.selected,
            onClick = entry.onClick,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp)
        )
    }
}

class MainActivity : ComponentActivity() {
    /** Latest notification-tap intent, observed by the Compose UI. */
    val newIntentState = mutableStateOf<Intent?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        newIntentState.value = intent
        setContent { ProFileManagerApp(newIntentState) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        newIntentState.value = intent
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProFileManagerApp(newIntentState: androidx.compose.runtime.State<Intent?>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    var overflowExpanded by remember { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val landscape = configuration.screenWidthDp > configuration.screenHeightDp
    var source by remember { mutableStateOf(PaneState()) }
    var phone by remember { mutableStateOf(PaneState()) }
    var activePane by remember { mutableStateOf(Pane.PHONE) }
    var selectedTab by remember { mutableStateOf(0) }
    var homeScreen by remember { mutableStateOf(true) }
    var categoryFilter by remember { mutableStateOf("All") }
    var gridMode by remember { mutableStateOf(true) }
    var viewStyle by remember { mutableStateOf("Medium icons") }
    var sortBy by remember { mutableStateOf("Name") }
    var sortAscending by remember { mutableStateOf(true) }
    var foldersFirst by remember { mutableStateOf(true) }
    var showThumbnails by remember { mutableStateOf(true) }
    var showHiddenSystemFiles by remember { mutableStateOf(false) }
    var viewMenuExpanded by remember { mutableStateOf(false) }
    var search by remember { mutableStateOf("") }
    var searchExpanded by remember { mutableStateOf(false) }
    var globalSearchOpen by remember { mutableStateOf(false) }
    var clipboardRootUri by remember { mutableStateOf<Uri?>(null) }
    var clipboard by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var cutMode by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<BrowserItem?>(null) }
    var previewQueue by remember { mutableStateOf<List<Pair<android.net.Uri, String>>>(emptyList()) }
    var mediaLibraryRefreshSignal by remember { mutableIntStateOf(0) }
    var history by remember { mutableStateOf<List<TransferJob>>(emptyList()) }
    var freeBytes by remember { mutableLongStateOf(runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes }.getOrDefault(0L)) }
    var sourceScanToken by remember { mutableIntStateOf(0) }
    var phoneScanToken by remember { mutableIntStateOf(0) }
    var layerShortcuts by remember { mutableStateOf<List<LayerShortcut>>(emptyList()) }
    var activeLayerLabel by remember { mutableStateOf("") }
    var pagesRestored by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("Choose a USB/SD folder and an Internal Storage folder.") }
    var details by remember { mutableStateOf<TransferJob?>(null) }
    var manageItem by remember { mutableStateOf<BrowserItem?>(null) }
    var managePane by remember { mutableStateOf(Pane.PHONE) }
    var deleteConfirmItems by remember { mutableStateOf<List<BrowserItem>>(emptyList()) }
    var renameText by remember { mutableStateOf("") }
    var newFolderDialog by remember { mutableStateOf(false) }
    var newFolderName by remember { mutableStateOf("") }
    var newTextFileDialog by remember { mutableStateOf(false) }
    var favoriteUris by remember { mutableStateOf<Set<String>>(emptySet()) }
    var pinnedFolders by remember { mutableStateOf<List<PinnedFolder>>(emptyList()) }
    var favoritesOnly by remember { mutableStateOf(false) }
    var converterCategory by remember { mutableStateOf("All") }
    var themeMode by remember { mutableStateOf("System") }
    var accentName by remember { mutableStateOf("Ocean Blue") }
    var confirmBeforeDelete by remember { mutableStateOf(true) }
    // Live removable volumes (USB OTG / SD) reported by Android itself.
    var externalVolumes by remember { mutableStateOf<List<ExternalVolumeInfo>>(emptyList()) }
    var volumeRefreshInFlight by remember { mutableStateOf(false) }
    var pendingVolumeUuid by remember { mutableStateOf<String?>(null) }
    // Volumes the user asked to eject: never auto-reattach these while they
    // are still mounted, or Safe Eject preparation would undo itself.
    var ejectPreparedKeys by remember { mutableStateOf<Set<String>>(emptySet()) }
    var ejectVolume by remember { mutableStateOf<ExternalVolumeInfo?>(null) }
    // Paste conflict prompt: destination pane + same-name files found there.
    var pasteConflictPane by remember { mutableStateOf<Pane?>(null) }
    var pasteConflictNames by remember { mutableStateOf<List<String>>(emptyList()) }
    // Copy completion reports + recycle bin badge + notification permission.
    var copyReports by remember { mutableStateOf<List<CopyReport>>(emptyList()) }
    var reportDialog by remember { mutableStateOf<CopyReport?>(null) }
    var recycleBinCount by remember { mutableIntStateOf(0) }
    var showNotificationRationale by remember { mutableStateOf(false) }
    var notificationRationaleDeclined by remember { mutableStateOf(false) }
    var lastAnnouncedVolumeKey by remember { mutableStateOf<String?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    var consoleMessage by remember { mutableStateOf("") }
    var renameError by remember { mutableStateOf<String?>(null) }
    var newFolderError by remember { mutableStateOf<String?>(null) }

    fun updatePane(which: Pane, value: PaneState) {
        if (which == Pane.SOURCE) source = value else phone = value
    }

    /** Count after the same filters PaneBrowser applies (search/category/favorites/hidden). */
    fun visibleCount(state: PaneState): Int = state.items.count { item ->
        val mime = (item.mimeType ?: item.doc.type).orEmpty().lowercase()
        val matchesCategory = when (categoryFilter) {
            "Video" -> mime.startsWith("video/")
            "Images" -> mime.startsWith("image/")
            "Documents" -> mime.startsWith("text/") || mime == "application/pdf" || mime.contains("document") || mime.contains("word") || mime.contains("spreadsheet") || mime.contains("presentation")
            else -> true
        }
        val lowerName = item.name.lowercase()
        val hiddenOrSystem = item.name.startsWith(".") ||
            lowerName in setOf("thumbs.db", "desktop.ini", ".ds_store", "ehthumbs.db", "system volume information", "\$recycle.bin")
        matchesCategory && (showHiddenSystemFiles || !hiddenOrSystem) &&
            item.name.contains(search, true) &&
            (!favoritesOnly || item.doc.uri.toString() in favoriteUris)
    }
    fun scan(which: Pane, folder: DocumentFile, root: DocumentFile, stack: List<DocumentFile>, shortcutLabel: String = folder.name ?: "Folder") {
        val token = if (which == Pane.SOURCE) ++sourceScanToken else ++phoneScanToken
        // Capture the owning page before the asynchronous scan starts. Reading the
        // mutable activeLayerLabel after the scan can update the wrong page if the
        // user switches tabs while the folder is loading.
        val pageLabelAtStart = activeLayerLabel
        val currentPane = if (which == Pane.SOURCE) source else phone
        updatePane(which, currentPane.copy(root = root, stack = stack, loading = true))
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (isProtectedInternalUri(folder.uri)) throw SecurityException("Android/data and Android/obb are restricted.")
                    folder.listFiles().map { doc ->
                        BrowserItem(doc, doc.isDirectory, if (doc.isDirectory) 0L else doc.length().coerceAtLeast(0L), doc.lastModified())
                    }.sortedWith(compareBy<BrowserItem> { !it.isDirectory }.thenComparator { x, y -> naturalNameCompare(x.name, y.name) })
                }
            }
            val latestToken = if (which == Pane.SOURCE) sourceScanToken else phoneScanToken
            if (token != latestToken) return@launch
            val current = PaneState(root, stack, result.getOrDefault(emptyList()), false)
            updatePane(which, current)
            if (pageLabelAtStart.isNotBlank()) {
                layerShortcuts = layerShortcuts.map { page ->
                    if (page.pane == which && page.label == pageLabelAtStart) {
                        // History stacks belong to the old root; carrying them
                        // across roots would send Back into another storage.
                        val sameRoot = page.root.uri == root.uri
                        page.copy(
                            folder = folder, root = root, stack = stack.toList(), isHome = false,
                            backStack = if (sameRoot) page.backStack else emptyList(),
                            forwardStack = if (sameRoot) page.forwardStack else emptyList()
                        )
                    } else page
                }
            }
            message = result.fold({ "${folder.name ?: "Folder"} • ${it.size} items" }, { "Cannot read folder: ${it.message}" })
        }
    }

    // Each page owns its own navigation history. The shared PaneState is only
    // the currently displayed page; history mutations are stored on its page record.
    fun navigatePage(which: Pane, folder: DocumentFile, root: DocumentFile, stack: List<DocumentFile>) {
        search = ""
        searchExpanded = false
        val current = if (which == Pane.SOURCE) source else phone
        val page = layerShortcuts.firstOrNull { it.pane == which && it.label == activeLayerLabel }
        if (page != null) {
            val currentFolder = current.stack.lastOrNull() ?: page.folder
            layerShortcuts = layerShortcuts.map {
                if (it.pane == which && it.label == page.label)
                    it.copy(backStack = it.backStack + listOf(current.stack), forwardStack = emptyList())
                else it
            }
        }
        scan(which, folder, root, stack, activeLayerLabel)
    }

    fun goBackInPage(): Boolean {
        val page = layerShortcuts.firstOrNull { it.pane == activePane && it.label == activeLayerLabel } ?: return false
        val targetStack = page.backStack.lastOrNull() ?: return false
        val target = targetStack.lastOrNull() ?: return false
        val currentStack = (if (activePane == Pane.SOURCE) source else phone).stack
        layerShortcuts = layerShortcuts.map {
            if (it.pane == page.pane && it.label == page.label)
                it.copy(backStack = it.backStack.dropLast(1), forwardStack = it.forwardStack + listOf(currentStack))
            else it
        }
        search = ""
        searchExpanded = false
        scan(page.pane, target, page.root, targetStack, page.label)
        return true
    }

    fun goForwardInPage(): Boolean {
        val page = layerShortcuts.firstOrNull { it.pane == activePane && it.label == activeLayerLabel } ?: return false
        val targetStack = page.forwardStack.lastOrNull() ?: return false
        val target = targetStack.lastOrNull() ?: return false
        val currentStack = (if (activePane == Pane.SOURCE) source else phone).stack
        layerShortcuts = layerShortcuts.map {
            if (it.pane == page.pane && it.label == page.label)
                it.copy(backStack = it.backStack + listOf(currentStack), forwardStack = it.forwardStack.dropLast(1))
            else it
        }
        search = ""
        searchExpanded = false
        scan(page.pane, target, page.root, targetStack, page.label)
        return true
    }

    fun scanCategory(category: String) {
        val token = ++phoneScanToken
        phone = phone.copy(loading = true)
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val collection = MediaStore.Files.getContentUri("external")
                    val columns = arrayOf(
                        MediaStore.Files.FileColumns._ID,
                        MediaStore.Files.FileColumns.DISPLAY_NAME,
                        MediaStore.Files.FileColumns.MIME_TYPE,
                        MediaStore.Files.FileColumns.SIZE,
                        MediaStore.Files.FileColumns.DATE_MODIFIED
                    )
                    val selection: String
                    val args: Array<String>
                    when (category) {
                        "Video" -> { selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"; args = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString()) }
                        "Images" -> { selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE}=?"; args = arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString()) }
                        "Documents" -> {
                            selection = "(${MediaStore.Files.FileColumns.MIME_TYPE} LIKE ? OR ${MediaStore.Files.FileColumns.MIME_TYPE} LIKE ? OR ${MediaStore.Files.FileColumns.MIME_TYPE} IN (?,?,?,?))"
                            args = arrayOf("application/%", "text/%", "application/pdf", "application/msword", "application/rtf", "application/vnd.oasis.opendocument.text")
                        }
                        "Downloads" -> {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                selection = "${MediaStore.Files.FileColumns.RELATIVE_PATH} LIKE ?"
                                args = arrayOf("Download/%")
                            } else {
                                selection = "${MediaStore.Files.FileColumns.DATA} LIKE ?"
                                args = arrayOf(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).absolutePath + "/%")
                            }
                        }
                        else -> { selection = "1"; args = emptyArray() }
                    }
                    val found = mutableListOf<BrowserItem>()
                    context.contentResolver.query(collection, columns, selection, args, "${MediaStore.Files.FileColumns.DISPLAY_NAME} COLLATE NOCASE ASC")?.use { cursor ->
                        val idCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns._ID)
                        val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DISPLAY_NAME)
                        val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.MIME_TYPE)
                        val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.SIZE)
                        val modifiedCol = cursor.getColumnIndexOrThrow(MediaStore.Files.FileColumns.DATE_MODIFIED)
                        // Bound category results so very large media libraries cannot freeze the UI.
                        while (cursor.moveToNext() && found.size < 2000) {
                            if (cursor.isNull(nameCol)) continue
                            runCatching {
                                val uri = ContentUris.withAppendedId(collection, cursor.getLong(idCol))
                                val doc = DocumentFile.fromSingleUri(context, uri) ?: return@runCatching
                                val mime = if (cursor.isNull(mimeCol)) null else cursor.getString(mimeCol)
                                found.add(BrowserItem(
                                    doc,
                                    false,
                                    if (cursor.isNull(sizeCol)) 0L else cursor.getLong(sizeCol).coerceAtLeast(0L),
                                    if (cursor.isNull(modifiedCol)) 0L else cursor.getLong(modifiedCol) * 1000L,
                                    mime
                                ))
                            }
                        }
                    }
                    found
                }
            }
            if (token != phoneScanToken) return@launch
            val root = DocumentFile.fromFile(Environment.getExternalStorageDirectory())
            val files = result.getOrDefault(emptyList())
            phone = PaneState(root, listOf(root), files, false)
            categoryFilter = "All"
            activePane = Pane.PHONE
            message = result.fold(
                { count -> if (count.size >= 2000) "$category: showing first 2,000 files. Use Search to narrow results." else "$category: ${count.size} files found" },
                { "Cannot load $category: ${it.message}" }
            )
        }
    }

    fun openInternalRoot() {
        val root = DocumentFile.fromFile(Environment.getExternalStorageDirectory())
        scan(Pane.PHONE, root, root, listOf(root))
        activePane = Pane.PHONE
    }

    // Background-copy notifications (progress, pause/resume, completion
    // report). Denied is fine: copying still works inside the app.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            notificationRationaleDeclined = true
            context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
                .edit().putBoolean("notification_rationale_declined", true).apply()
        }
        message = if (granted) {
            "Notifications on: copy progress and the completion report will appear even with the screen off. • Notification ဖွင့်ပြီးပါပြီ။"
        } else {
            "Notifications off: copying still works in the app; check File Console for progress and the report. • Notification မဖွင့်လည်း copy ဆက်လုပ်ပါမည်။"
        }
    }

    val mediaReadPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // "All" means browse internal storage, not a flat MediaStore list.
        if (granted) {
            if (categoryFilter == "All") openInternalRoot() else scanCategory(categoryFilter)
        }
        else { message = "Media and file access permission was denied."; homeScreen = true; phone = phone.copy(loading = false) }
    }

    val legacyStoragePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val required = if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
            listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            listOf(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        }
        if (required.all { grants[it] == true }) {
            openInternalRoot()
            message = "Internal storage access granted."
        } else {
            message = "Storage permission denied. Grant access or choose an accessible folder."
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            // Picker cancelled: keep any previous state, never loop dialogs.
            pendingVolumeUuid = null
            message = "USB/SD access not allowed yet. Tap the drive again when ready. • " +
                "ခွင့်ပြုချက် မပေးရသေးပါ။ အဆင်သင့်ဖြစ်မှ drive ကို ပြန်နှိပ်ပါ။"
        } else runCatching {
            val pickedVolume = ExternalVolumes.volumeKeyOfUri(uri)
            val expected = pendingVolumeUuid
            pendingVolumeUuid = null
            require(!pickedVolume.equals("primary", ignoreCase = true)) {
                "That is Phone Storage, not the USB/SD drive. Tap the USB drive and choose its top folder, then Allow. • " +
                    "ဒါက ဖုန်း Storage ဖြစ်နေပါတယ်။ USB drive ရဲ့ အပေါ်ဆုံး folder ကို ရွေးပြီး Allow နှိပ်ပါ။"
            }
            require(expected == null || pickedVolume.equals(expected, ignoreCase = true)) {
                "That folder is on a different drive. Tap the USB drive shown in the app and choose its top folder, then Allow. • " +
                    "တခြား drive က folder ဖြစ်နေပါတယ်။ App မှာပြတဲ့ USB drive ကို နှိပ်ပြီး အပေါ်ဆုံး folder ကို ရွေးပါ။"
            }
            val prefs = context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
            val previous = prefs.getString("source_tree_uri", null)
            // Persist read+write so the next plug-in opens directly. Some
            // providers offer read-only grants; that must not lose the pick.
            val persisted = runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
                true
            }.getOrDefault(false)
            if (persisted) {
                prefs.edit().putString("source_tree_uri", uri.toString()).apply()
                // Release the replaced grant so persisted permissions do not pile up.
                if (previous != null && previous != uri.toString()) {
                    runCatching {
                        context.contentResolver.releasePersistableUriPermission(
                            Uri.parse(previous),
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        )
                    }
                }
            }
            val root = DocumentFile.fromTreeUri(context, uri) ?: error("Cannot open source folder")
            ejectPreparedKeys = ejectPreparedKeys - (pickedVolume?.lowercase() ?: "")
            scan(Pane.SOURCE, root, root, listOf(root))
            activePane = Pane.SOURCE
            homeScreen = false
            selectedTab = 0
            message = if (persisted) {
                "USB/SD drive connected. Next time it will open directly. • ချိတ်ဆက်ပြီးပါပြီ။ နောက်တစ်ခါ တန်းပွင့်ပါမယ်။"
            } else {
                "USB/SD drive opened for this session (Android did not offer a lasting grant). • ဒီတစ်ခါ ဖွင့်ထားပါသည်။"
            }
        }.onFailure { message = it.message ?: "Source permission failed" }
    }
    val allFilesAccessLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            val rootFile = Environment.getExternalStorageDirectory()
            val root = DocumentFile.fromFile(rootFile)
            if (categoryFilter != "All") scanCategory(categoryFilter) else scan(Pane.PHONE, root, root, listOf(root))
            activePane = Pane.PHONE
            message = "Internal Shared Storage access granted."
        } else {
            message = "All files access was not granted. Internal storage browsing remains limited."
            homeScreen = true
            phone = phone.copy(loading = false)
        }
    }
    val phonePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) runCatching {
            val id = android.provider.DocumentsContract.getTreeDocumentId(uri)
            require(id.substringBefore(':').equals("primary", true)) { "Choose Internal shared storage, not SD card." }
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putString("phone_tree_uri", uri.toString()).apply()
            val root = DocumentFile.fromTreeUri(context, uri) ?: error("Cannot open destination folder")
            scan(Pane.PHONE, root, root, listOf(root))
            activePane = Pane.PHONE
        }.onFailure { message = "Phone storage selection failed: ${it.message}" }
    }

    fun requestAllFilesAccess() {
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                if (Environment.isExternalStorageManager()) {
                    openInternalRoot()
                } else {
                    val appSettings = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${context.packageName}"))
                    val settingsIntent = if (appSettings.resolveActivity(context.packageManager) != null) appSettings
                        else Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                    runCatching { allFilesAccessLauncher.launch(settingsIntent) }
                        .onFailure { message = "Cannot open All files access settings. Use Choose Folder for limited access." }
                }
            }
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> {
                val required = arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE, android.Manifest.permission.WRITE_EXTERNAL_STORAGE)
                if (required.all { context.checkSelfPermission(it) == android.content.pm.PackageManager.PERMISSION_GRANTED }) {
                    openInternalRoot()
                } else {
                    legacyStoragePermissionLauncher.launch(required)
                }
            }
            else -> {
                message = "Android 10 uses scoped storage. Choose an accessible folder once to browse it inside this app."
                phonePicker.launch(null)
            }
        }
    }

    fun selectAdjacentPage(direction: Int) {
        if (selectedTab != 0 || layerShortcuts.size < 2) return
        val currentIndex = layerShortcuts.indexOfFirst { it.pane == activePane && it.label == activeLayerLabel }
        if (currentIndex < 0) return
        val nextIndex = (currentIndex + direction + layerShortcuts.size) % layerShortcuts.size
        val next = layerShortcuts[nextIndex]
        activePane = next.pane
        activeLayerLabel = next.label
        homeScreen = next.isHome
        selectedTab = 0
        categoryFilter = "All"
        search = ""
        searchExpanded = false
        if (!next.isHome) scan(next.pane, next.folder, next.root, next.stack, next.label)
    }

    fun pageSwipeModifier(): Modifier = Modifier.pointerInput(layerShortcuts, activeLayerLabel, activePane, selectedTab, homeScreen) {
        if (selectedTab == 0 && layerShortcuts.size > 1) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var totalX = 0f
                var totalY = 0f
                var tracking = true
                while (tracking) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull()
                    if (change == null) {
                        tracking = false
                    } else {
                        val delta = change.position - change.previousPosition
                        totalX += delta.x
                        totalY += delta.y
                        if (abs(totalX) > abs(totalY) * 1.2f && abs(totalX) > 18f) change.consume()
                        tracking = change.pressed
                    }
                }
                if (abs(totalX) > 90f && abs(totalX) > abs(totalY) * 1.25f) {
                    selectAdjacentPage(if (totalX < 0f) 1 else -1)
                }
            }
        }
    }

    /**
     * Delete with Recycle Bin semantics: phone internal-storage items move
     * to the bin (restorable); USB/SD items are permanent (the confirmation
     * dialog says so before this runs). Counts come from actual results.
     */
    fun performDelete(items: List<BrowserItem>, which: Pane) {
        managePane = which
        scope.launch {
            val deletable = deletableSelection(items) { isProtectedInternalUri(it.doc.uri) }
            val outcome = withContext(Dispatchers.IO) {
                var binned = 0
                var permanent = 0
                var failed = 0
                deletable.forEach { target ->
                    val ok = if (RecycleBin.isRecyclable(target.doc.uri)) {
                        if (RecycleBin.moveToBin(context, target.doc)) {
                            binned++
                            true
                        } else false
                    } else {
                        val deleted = runCatching {
                            target.doc.exists() && target.doc.delete()
                        }.getOrDefault(false)
                        if (deleted) permanent++
                        deleted
                    }
                    if (!ok) failed++
                }
                Triple(binned, permanent, failed + (items.size - deletable.size))
            }
            val (binned, permanent, failed) = outcome
            message = buildString {
                if (binned > 0) append("Moved $binned item(s) to Recycle Bin \u2022 Bin ထဲ ရွှေ့ပြီးပြီ (Restore ပြန်လုပ်လို့ရသည်)")
                if (permanent > 0) {
                    if (isNotEmpty()) append(" \u2022 ")
                    append("Permanently deleted $permanent item(s)")
                }
                if (failed > 0) {
                    if (isNotEmpty()) append(" \u2022 ")
                    append("$failed skipped/failed")
                }
                if (isEmpty()) append("Nothing was deleted.")
            }
            recycleBinCount = withContext(Dispatchers.IO) { RecycleBin.items(context).size }
            val paneState = if (which == Pane.SOURCE) source else phone
            paneState.stack.lastOrNull()?.let { scan(which, it, paneState.root ?: it, paneState.stack) }
        }
    }

    fun requestDelete(items: List<BrowserItem>, which: Pane) {
        managePane = which
        if (confirmBeforeDelete) {
            deleteConfirmItems = items
            return
        }
        performDelete(items, which)
    }

    fun openHomeCategory(category: String) {
        layerShortcuts = layerShortcuts.map {
            if (it.label == activeLayerLabel) {
                it.copy(pane = Pane.PHONE, isHome = false, backStack = emptyList(), forwardStack = emptyList())
            } else it
        }
        homeScreen = false
        categoryFilter = category
        search = ""
        searchExpanded = false
        activePane = Pane.PHONE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()) {
            requestAllFilesAccess()
        } else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestAllFilesAccess()
        } else if (Build.VERSION.SDK_INT == Build.VERSION_CODES.Q &&
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            mediaReadPermissionLauncher.launch(android.Manifest.permission.READ_EXTERNAL_STORAGE)
        } else {
            scanCategory(category)
        }
    }


    fun togglePinFolder(item: BrowserItem) {
        if (!item.isDirectory) return
        val key = item.doc.uri.toString()
        pinnedFolders = if (pinnedFolders.any { it.uri == key }) {
            message = "Unpinned ${item.name}."
            pinnedFolders.filterNot { it.uri == key }
        } else {
            message = "Pinned ${item.name} to top."
            pinnedFolders + PinnedFolder(key, item.name)
        }
        PinnedFolderStore.save(context, pinnedFolders)
    }

    fun openPinnedFolder(pin: PinnedFolder) {
        val folder = PinnedFolderStore.resolve(context, pin)
        if (folder == null) {
            message = "Pinned folder not found: ${pin.name}. It may have been moved or deleted."
            return
        }
        val (root, stack) = PinnedFolderStore.stackFor(folder)
        // A USB/SD pin belongs in the USB pane so its label is truthful;
        // internal (primary / file://) pins stay in the Phone pane.
        val volume = if (folder.uri.scheme == "content") {
            val documentId = runCatching { DocumentsContract.getDocumentId(folder.uri) }.getOrNull()
                ?: runCatching { DocumentsContract.getTreeDocumentId(folder.uri) }.getOrNull()
            documentId?.substringBefore(':')
        } else null
        val pane = if (volume != null && !volume.equals("primary", ignoreCase = true)) {
            Pane.SOURCE
        } else {
            Pane.PHONE
        }
        homeScreen = false
        selectedTab = 0
        categoryFilter = "All"
        search = ""
        searchExpanded = false
        activePane = pane
        // The page is repurposed to the pinned root: drop its old history.
        layerShortcuts = layerShortcuts.map {
            if (it.label == activeLayerLabel) {
                it.copy(pane = pane, isHome = false, backStack = emptyList(), forwardStack = emptyList())
            } else it
        }
        scan(pane, folder, root, stack)
    }

    // ---- Removable volumes (USB OTG / SD): detection, open, safe eject ----

    fun sourceVolumeKey(): String? = source.root?.uri?.let { ExternalVolumes.volumeKeyOfUri(it) }

    fun clearSourceForVolume(volume: ExternalVolumeInfo) {
        if (source.root?.uri?.let { ExternalVolumes.isUriOnVolume(it, volume) } == true) {
            source = PaneState()
            sourceScanToken++
        }
        if (clipboardRootUri?.let { ExternalVolumes.isUriOnVolume(it, volume) } == true) {
            clipboard = emptyList()
            clipboardRootUri = null
            cutMode = false
        }
        if (preview?.doc?.uri?.let { ExternalVolumes.isUriOnVolume(it, volume) } == true) {
            preview = null
            previewQueue = emptyList()
        }
        // Pages rooted on the removed volume would show stale listings;
        // drop them and move to a surviving page (or Home) if needed.
        val remainingPages = layerShortcuts.filterNot {
            ExternalVolumes.isUriOnVolume(it.root.uri, volume)
        }
        if (remainingPages.size != layerShortcuts.size) {
            layerShortcuts = remainingPages
            if (remainingPages.none { it.label == activeLayerLabel && it.pane == activePane }) {
                val next = remainingPages.firstOrNull()
                if (next != null) {
                    activePane = next.pane
                    activeLayerLabel = next.label
                    homeScreen = next.isHome
                    selectedTab = 0
                    search = ""
                    searchExpanded = false
                    if (!next.isHome) scan(next.pane, next.folder, next.root, next.stack, next.label)
                } else {
                    activeLayerLabel = ""
                    homeScreen = true
                }
            }
        }
    }

    /**
     * Re-read Android's mounted-volume list and reconcile the USB pane:
     * a plugged stick attaches by itself when access is already available
     * (All-files access or a persisted SAF grant); an unplugged/ejected
     * stick clears its pane with a friendly message instead of stale
     * listings or crashes. Never navigates the user anywhere.
     */
    fun refreshExternalVolumes() {
        if (volumeRefreshInFlight) return
        volumeRefreshInFlight = true
        scope.launch {
            try {
                val volumes = withContext(Dispatchers.IO) { ExternalVolumes.list(context) }
                externalVolumes = volumes
                // Forget eject preparations for volumes that are truly gone,
                // so plugging the same stick back in attaches it again.
                ejectPreparedKeys = ejectPreparedKeys.filter { key ->
                    volumes.any { it.key == key }
                }.toSet()
                val attachedKey = sourceVolumeKey()
                if (attachedKey != null && !attachedKey.equals("primary", true) &&
                    volumes.none { it.uuid?.equals(attachedKey, true) == true }
                ) {
                    val gone = ExternalVolumeInfo(
                        uuid = attachedKey, description = "USB / SD", path = null,
                        totalBytes = 0L, freeBytes = 0L, state = Environment.MEDIA_UNMOUNTED,
                        isRemovable = true
                    )
                    clearSourceForVolume(gone)
                    val removedKey = "removed:${attachedKey.lowercase()}"
                    if (lastAnnouncedVolumeKey != removedKey) {
                        lastAnnouncedVolumeKey = removedKey
                        message = "USB/SD drive removed. Copy jobs that were running are kept in File Console for retry. • " +
                            "USB/SD drive ဖြုတ်လိုက်ပါပြီ။ လုပ်လက်စ copy များကို File Console မှာ ပြန်လုပ်နိုင်ပါသည်။"
                    }
                    return@launch
                }
                if (source.root == null) {
                    val volume = volumes.firstOrNull {
                        it.mounted && it.key !in ejectPreparedKeys
                    } ?: return@launch
                    val persisted = ExternalVolumes.persistedTreeUri(context, volume)
                    val direct = if (persisted == null) {
                        withContext(Dispatchers.IO) { ExternalVolumes.directRootFile(context, volume) }
                    } else null
                    when {
                        persisted != null -> {
                            val root = DocumentFile.fromTreeUri(context, persisted)
                            if (root != null && root.exists()) {
                                scan(Pane.SOURCE, root, root, listOf(root))
                                val announceKey = "connected:${volume.key}"
                                if (lastAnnouncedVolumeKey != announceKey) {
                                    lastAnnouncedVolumeKey = announceKey
                                    message = "${volume.description} connected • ချိတ်ဆက်ထားသည် — USB/SD မှာ ကြည့်နိုင်ပါပြီ။"
                                }
                            }
                        }
                        direct != null -> {
                            val root = DocumentFile.fromFile(direct)
                            scan(Pane.SOURCE, root, root, listOf(root))
                            val announceKey = "connected:${volume.key}"
                            if (lastAnnouncedVolumeKey != announceKey) {
                                lastAnnouncedVolumeKey = announceKey
                                message = "${volume.description} connected • ချိတ်ဆက်ထားသည် — USB/SD မှာ ကြည့်နိုင်ပါပြီ။"
                            }
                        }
                        else -> {
                            // Detected but needs the one-time SAF allow step;
                            // the Home/drawer card says so and tapping opens
                            // the picker pre-pointed at this drive.
                            val announceKey = "detected:${volume.key}"
                            if (lastAnnouncedVolumeKey != announceKey) {
                                lastAnnouncedVolumeKey = announceKey
                                message = "${volume.description} detected. Tap it once and Allow to browse. • " +
                                    "Drive တွေ့ပါပြီ။ တစ်ခါနှိပ်ပြီး Allow ပေးပါ။"
                            }
                        }
                    }
                }
            } finally {
                volumeRefreshInFlight = false
            }
        }
    }

    /** Open a detected volume in the USB pane, asking for access only if needed. */
    fun openExternalVolume(volume: ExternalVolumeInfo) {
        selectedTab = 0
        homeScreen = false
        categoryFilter = "All"
        activePane = Pane.SOURCE
        search = ""
        searchExpanded = false
        layerShortcuts = layerShortcuts.map {
            if (it.label == activeLayerLabel) {
                if (it.pane != Pane.SOURCE) {
                    it.copy(pane = Pane.SOURCE, isHome = false, backStack = emptyList(), forwardStack = emptyList())
                } else it.copy(pane = Pane.SOURCE, isHome = false)
            } else it
        }
        ejectPreparedKeys = ejectPreparedKeys - volume.key
        lastAnnouncedVolumeKey = null
        val persisted = ExternalVolumes.persistedTreeUri(context, volume)
        if (persisted != null) {
            val root = DocumentFile.fromTreeUri(context, persisted)
            if (root != null && root.exists()) {
                scan(Pane.SOURCE, root, root, listOf(root))
                return
            }
        }
        scope.launch {
            val direct = withContext(Dispatchers.IO) { ExternalVolumes.directRootFile(context, volume) }
            if (direct != null) {
                val root = DocumentFile.fromFile(direct)
                scan(Pane.SOURCE, root, root, listOf(root))
            } else {
                pendingVolumeUuid = volume.uuid
                message = "Allow access once: choose this drive's top folder, then tap Allow. • " +
                    "တစ်ခါ ခွင့်ပြုပေးပါ — drive ရဲ့ အပေါ်ဆုံး folder ကို ရွေးပြီး Allow နှိပ်ပါ။"
                runCatching { sourcePicker.launch(ExternalVolumes.safInitialUri(volume)) }
                    .onFailure {
                        pendingVolumeUuid = null
                        message = "Could not open Android's folder picker on this phone. • Folder ရွေးတဲ့ screen ဖွင့်မရပါ။"
                    }
            }
        }
    }

    /** Active transfer jobs reading from or writing to this volume. */
    fun activeOpsOnVolume(volume: ExternalVolumeInfo): List<TransferJob> =
        history.filter { job ->
            job.isActive &&
                (ExternalVolumes.isUriOnVolume(Uri.parse(job.sourceUri), volume) ||
                    ExternalVolumes.isUriOnVolume(Uri.parse(job.destinationUri), volume))
        }

    fun openStorageSettings() {
        val candidates = listOf(
            Intent(Settings.ACTION_INTERNAL_STORAGE_SETTINGS),
            Intent("android.settings.STORAGE_SETTINGS"),
            Intent(Settings.ACTION_SETTINGS)
        )
        val intent = candidates.firstOrNull {
            runCatching { it.resolveActivity(context.packageManager) != null }.getOrDefault(false)
        }
        if (intent == null) {
            message = "Open phone Settings › Storage, tap the USB drive, then Eject. • " +
                "ဖုန်း Settings › Storage မှာ USB drive ကို နှိပ်ပြီး Eject လုပ်ပါ။"
            return
        }
        runCatching { context.startActivity(intent) }.onFailure {
            message = "Open phone Settings › Storage, tap the USB drive, then Eject. • " +
                "ဖုန်း Settings › Storage မှာ USB drive ကို နှိပ်ပြီး Eject လုပ်ပါ။"
        }
    }

    /**
     * App-side Safe Eject preparation. Honest limit: a normal app cannot
     * force-unmount USB OTG on modern Android (system permission), so this
     * stops/clears everything this app holds on the volume, then hands over
     * to system Storage settings for the real Eject tap. It never claims
     * the drive is ejected while Android still reports it mounted; the
     * live volume refresh confirms disappearance afterwards.
     */
    fun prepareEject(volume: ExternalVolumeInfo) {
        ejectPreparedKeys = ejectPreparedKeys + volume.key
        clearSourceForVolume(volume)
        ejectVolume = null
        message = "App is ready: no files open on ${volume.description}. In Storage settings tap the drive › Eject, wait, then unplug. • " +
            "App ဘက်က အဆင်သင့်ဖြစ်ပါပြီ။ Storage settings မှာ drive ကို နှိပ်ပြီး Eject လုပ်၊ ခဏစောင့်ပြီးမှ ဖြုတ်ပါ။"
        openStorageSettings()
    }

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
        viewStyle = prefs.getString("view_style", "Medium icons") ?: "Medium icons"
        gridMode = viewStyle.endsWith("icons")
        sortBy = prefs.getString("sort_by", "Name") ?: "Name"
        sortAscending = prefs.getBoolean("sort_ascending", true)
        foldersFirst = prefs.getBoolean("folders_first", true)
        showThumbnails = prefs.getBoolean("show_video_thumbnails", true)
        showHiddenSystemFiles = prefs.getBoolean("show_hidden_system_files", false)
        favoriteUris = prefs.getStringSet("favorite_uris", emptySet())?.toSet() ?: emptySet()
        pinnedFolders = PinnedFolderStore.load(context)
        themeMode = prefs.getString("theme_mode", "System") ?: "System"
        accentName = prefs.getString("accent_name", "Ocean Blue") ?: "Ocean Blue"
        confirmBeforeDelete = prefs.getBoolean("confirm_before_delete", true)
        notificationRationaleDeclined = prefs.getBoolean("notification_rationale_declined", false)

        // Restore open pages and their independent folder/back/forward stacks.
        var restoredPagesFound = false
        try {
            val saved = prefs.getString("open_pages_v1", null)
            if (!saved.isNullOrBlank()) {
                val array = JSONArray(saved)
                fun stringArray(value: JSONArray): List<String> = (0 until value.length()).mapNotNull { value.optString(it).takeIf(String::isNotBlank) }
                fun resolveStack(root: DocumentFile, rootUri: Uri, item: JSONObject, key: String): List<DocumentFile>? {
                    val uriArray = item.optJSONArray(key + "Uris")
                    if (uriArray != null && uriArray.length() > 0) {
                        val resolved = mutableListOf(root)
                        for (index in 1 until uriArray.length()) {
                            val raw = uriArray.optString(index)
                            val childUri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
                            val child = runCatching {
                                if (rootUri.scheme == "content" && childUri.authority == rootUri.authority) {
                                    val authority = rootUri.authority ?: return@runCatching null
                                    val documentId = DocumentsContract.getDocumentId(childUri)
                                    val childTree = DocumentsContract.buildTreeDocumentUri(authority, documentId)
                                    DocumentFile.fromTreeUri(context, childTree)
                                } else DocumentFile.fromSingleUri(context, childUri)
                            }.getOrNull() ?: return null
                            if (!child.exists() || !child.isDirectory) return null
                            resolved.add(child)
                        }
                        return resolved
                    }
                    // Backward compatibility for v1 name-only state. Resolve only unique
                    // child names; duplicate names must never restore to an arbitrary folder.
                    val names = stringArray(item.optJSONArray(key) ?: JSONArray())
                    if (names.isEmpty()) return listOf(root)
                    val resolved = mutableListOf(root)
                    var current = root
                    for (name in names.drop(1)) {
                        val matches = runCatching { current.listFiles().filter { it.name == name && it.isDirectory } }.getOrDefault(emptyList())
                        if (matches.size != 1) return null
                        current = matches.single()
                        resolved.add(current)
                    }
                    return resolved
                }
                val restored = mutableListOf<LayerShortcut>()
                for (index in 0 until array.length()) {
                    val item = array.optJSONObject(index) ?: continue
                    val rootUri = Uri.parse(item.optString("rootUri"))
                    val rootPath = rootUri.path
                    if (rootUri.scheme == "file" && rootPath.isNullOrBlank()) continue
                    val root = if (rootUri.scheme == "file") DocumentFile.fromFile(File(rootPath!!))
                        else {
                            val granted = context.contentResolver.persistedUriPermissions.any { it.uri == rootUri && it.isReadPermission }
                            if (!granted) continue
                            DocumentFile.fromTreeUri(context, rootUri)
                        }
                    if (root == null || !root.exists() || !root.isDirectory) continue
                    val stack = resolveStack(root, rootUri, item, "stack") ?: continue
                    fun historyStacks(key: String): List<List<DocumentFile>> {
                        val histories = item.optJSONArray(key) ?: JSONArray()
                        return (0 until histories.length()).mapNotNull { h ->
                            val historyItem = JSONObject().put(key, histories.optJSONArray(h) ?: JSONArray())
                            val uriHistory = item.optJSONArray(key + "Uris")?.optJSONArray(h)
                            if (uriHistory != null) historyItem.put(key + "Uris", uriHistory)
                            resolveStack(root, rootUri, historyItem, key)
                        }.takeLast(40)
                    }
                    val pane = if (item.optString("pane") == "SOURCE") Pane.SOURCE else Pane.PHONE
                    restored.add(LayerShortcut(pane, stack.last(), root, stack, item.optString("label"), historyStacks("back"), historyStacks("forward"), item.optBoolean("isHome", false)))
                }
                if (restored.isNotEmpty()) {
                    restoredPagesFound = true
                    layerShortcuts = restored.take(8)
                    activeLayerLabel = prefs.getString("active_page_label", restored.first().label) ?: restored.first().label
                    activePane = if (prefs.getString("active_page_pane", "PHONE") == "SOURCE") Pane.SOURCE else Pane.PHONE
                    val page = layerShortcuts.firstOrNull { it.label == activeLayerLabel && it.pane == activePane } ?: layerShortcuts.first()
                    activeLayerLabel = page.label
                    activePane = page.pane
                    homeScreen = page.isHome
                    if (!page.isHome) scan(page.pane, page.folder, page.root, page.stack, page.label)
                }
            }
        } catch (_: Throwable) { }
        pagesRestored = true
        when {
            !restoredPagesFound && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() -> openInternalRoot()
            !restoredPagesFound && Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> {
                val granted = context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) openInternalRoot()
            }
        }
        if (!restoredPagesFound) prefs.getString("source_tree_uri", null)?.let { saved ->
            runCatching {
                val uri = Uri.parse(saved)
                val root = DocumentFile.fromTreeUri(context, uri) ?: error("Saved source folder is unavailable")
                scan(Pane.SOURCE, root, root, listOf(root))
            }.onFailure { message = "Reconnect/select USB or SD folder: ${it.message}" }
        }
        if (!restoredPagesFound && phone.root == null) {
            prefs.getString("phone_tree_uri", null)?.let { saved ->
                runCatching {
                val uri = Uri.parse(saved)
                val root = DocumentFile.fromTreeUri(context, uri) ?: error("Saved phone folder is unavailable")
                scan(Pane.PHONE, root, root, listOf(root))
                }.onFailure { message = "Select Phone Storage folder again: ${it.message}" }
            }
        }
        // Seed Page 1 on first launch so the pages strip and page history
        // exist from the start, even before any folder is opened.
        if (layerShortcuts.isEmpty()) {
            val seedRoot = phone.root
                ?: DocumentFile.fromFile(Environment.getExternalStorageDirectory())
            layerShortcuts = listOf(
                LayerShortcut(
                    Pane.PHONE,
                    phone.stack.lastOrNull() ?: seedRoot,
                    seedRoot,
                    phone.stack.ifEmpty { listOf(seedRoot) },
                    "Page 1",
                    isHome = homeScreen
                )
            )
            activeLayerLabel = "Page 1"
            activePane = Pane.PHONE
        }
        // Never force All-files access (or any storage permission) into
        // Settings on cold start. The in-app grant card on Home / Phone
        // Storage explains it; Settings opens only from an explicit tap.
        // A batch may have finished while the app was killed (HyperOS
        // background limits): finalize its report now, and run the user's
        // recycle-bin auto-delete if they enabled it.
        withContext(Dispatchers.IO) {
            runCatching { CopyReports.maybeFinalize(context) }
            runCatching { RecycleBin.autoCleanup(context) }
        }
        while (true) {
            history = TransferQueue.all(context)
            copyReports = CopyReports.all(context)
            recycleBinCount = withContext(Dispatchers.IO) {
                runCatching { RecycleBin.items(context).size }.getOrDefault(0)
            }
            freeBytes = runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes }.getOrDefault(0L)
            delay(1200)
        }
    }

    LaunchedEffect(layerShortcuts, activePane, activeLayerLabel, pagesRestored) {
        if (pagesRestored) runCatching {
            fun encodeStack(stack: List<DocumentFile>) = JSONArray().apply { stack.forEach { put(it.name ?: "") } }
            fun encodeStackUris(stack: List<DocumentFile>) = JSONArray().apply { stack.forEach { put(it.uri.toString()) } }
            val pages = JSONArray()
            layerShortcuts.forEach { page ->
                pages.put(JSONObject().apply {
                    put("pane", page.pane.name)
                    put("label", page.label)
                    put("isHome", page.isHome)
                    put("rootUri", page.root.uri.toString())
                    put("stack", encodeStack(page.stack))
                    put("stackUris", encodeStackUris(page.stack))
                    put("back", JSONArray().apply { page.backStack.forEach { put(encodeStack(it)) } })
                    put("backUris", JSONArray().apply { page.backStack.forEach { put(encodeStackUris(it)) } })
                    put("forward", JSONArray().apply { page.forwardStack.forEach { put(encodeStack(it)) } })
                    put("forwardUris", JSONArray().apply { page.forwardStack.forEach { put(encodeStackUris(it)) } })
                })
            }
            context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit()
                .putString("open_pages_v1", pages.toString())
                .putString("active_page_label", activeLayerLabel)
                .putString("active_page_pane", activePane.name)
                .apply()
        }
    }

    // Live volume changes: StorageVolumeCallback (Android 11+), media
    // mount/eject broadcasts, returning to the app, and a gentle poll as a
    // safety net for OEMs whose callbacks lag (MIUI/HyperOS included).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        refreshExternalVolumes()
        val storageManager = context.getSystemService(StorageManager::class.java)
        val volumeCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            object : StorageManager.StorageVolumeCallback() {
                override fun onStateChanged(volume: StorageVolume) {
                    refreshExternalVolumes()
                }
            }
        } else null
        if (volumeCallback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching {
                storageManager?.registerStorageVolumeCallback(context.mainExecutor, volumeCallback)
            }
        }
        val mediaReceiver = object : BroadcastReceiver() {
            override fun onReceive(receiverContext: Context?, intent: Intent?) {
                refreshExternalVolumes()
            }
        }
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_MEDIA_MOUNTED)
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addAction(Intent.ACTION_MEDIA_EJECT)
                addAction(Intent.ACTION_MEDIA_REMOVED)
                addAction(Intent.ACTION_MEDIA_BAD_REMOVAL)
                addDataScheme("file")
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(mediaReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(mediaReceiver, filter)
            }
        }
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refreshExternalVolumes()
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        onDispose {
            if (volumeCallback != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                runCatching { storageManager?.unregisterStorageVolumeCallback(volumeCallback) }
            }
            runCatching { context.unregisterReceiver(mediaReceiver) }
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
        }
    }
    LaunchedEffect(Unit) {
        while (true) {
            delay(2500)
            refreshExternalVolumes()
        }
    }
    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) refreshExternalVolumes()
    }

    // Notification taps (copy progress / completion report) open File
    // Console, showing the tapped batch's report when one was named.
    LaunchedEffect(newIntentState.value) {
        val intent = newIntentState.value ?: return@LaunchedEffect
        val openTab = intent.getIntExtra(CopyReports.EXTRA_OPEN_TAB, -1)
        if (openTab == CopyReports.TAB_FILE_CONSOLE) {
            selectedTab = 1
            homeScreen = false
            history = TransferQueue.all(context)
            copyReports = CopyReports.all(context)
            val batchId = intent.getStringExtra(CopyReports.EXTRA_REPORT_BATCH_ID)
            if (!batchId.isNullOrBlank()) {
                reportDialog = CopyReports.byBatchId(context, batchId)
            }
        }
    }

    LaunchedEffect(viewStyle, sortBy, sortAscending, foldersFirst, showThumbnails, showHiddenSystemFiles) {
        context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit()
            .putString("view_style", viewStyle)
            .putString("sort_by", sortBy)
            .putBoolean("sort_ascending", sortAscending)
            .putBoolean("folders_first", foldersFirst)
            .putBoolean("show_video_thumbnails", showThumbnails)
            .putBoolean("show_hidden_system_files", showHiddenSystemFiles)
            .apply()
    }

    /**
     * Queue a paste. [conflictPolicy] is null on the first attempt: if any
     * same-name files already sit in the destination folder, the user is
     * asked first (skip / keep both / replace / cancel) and nothing is
     * queued until they choose. The worker additionally never overwrites
     * unless the job explicitly carries the replace policy.
     */
    fun pasteTo(which: Pane, conflictPolicy: String? = null) {
        val destinationState = if (which == Pane.SOURCE) source else phone
        val target = destinationState.stack.lastOrNull()
        if (target == null || clipboard.isEmpty()) {
            message = "Choose a destination page and copy/cut files first."
            return
        }
        if (isProtectedInternalUri(target.uri)) {
            message = "Android/data and Android/obb are restricted destinations."
            return
        }
        val destinationRootUri = destinationState.root?.uri ?: run {
            message = "Choose the destination storage again; its root folder is unavailable."
            return
        }
        val destinationTreeUri = if (destinationRootUri.scheme == "file") destinationRootUri else {
            runCatching {
                val authority = destinationRootUri.authority ?: error("Destination provider is unavailable.")
                DocumentsContract.buildTreeDocumentUri(authority, DocumentsContract.getTreeDocumentId(destinationRootUri))
            }.getOrElse {
                message = "Cannot resolve destination storage permission: ${it.message}"
                return
            }
        }
        val destinationPath = destinationState.stack.drop(1).map { it.name ?: "" }
        if (destinationPath.any { it.isBlank() }) {
            message = "Cannot resolve the selected destination folder path."
            return
        }
        val items = clipboard.toList()
        val sourceRootUri = clipboardRootUri
        val move = cutMode
        scope.launch {
            val collectionResults = withContext(Dispatchers.IO) {
                items.map { uri -> runCatching { collectFolderTransferFiles(context, sourceRootUri, uri) } }
            }
            val collectionFailure = collectionResults.firstOrNull { it.isFailure }?.exceptionOrNull()
            if (collectionFailure != null) {
                message = "Clipboard preserved: a source is unavailable or its SAF permission expired. Reconnect the storage and grant access again. " + (collectionFailure.message ?: "")
                return@launch
            }
            val files = collectionResults.flatMap { it.getOrDefault(emptyList()) }
            if (files.isEmpty()) {
                message = "The selected source folders are empty or unavailable. Clipboard is preserved."
                return@launch
            }
            // Same-name conflict check against the destination folder itself
            // (top level; nested folder contents keep the worker's safe
            // skip-existing behaviour unless Replace was chosen).
            val destinationNames = withContext(Dispatchers.IO) {
                runCatching { target.listFiles().mapNotNull { it.name?.lowercase() }.toSet() }
                    .getOrDefault(emptySet())
            }
            val clashNames = files
                .filter { it.relativePath.isEmpty() && it.name.lowercase() in destinationNames }
                .map { it.name }
                .distinct()
            if (clashNames.isNotEmpty() && conflictPolicy == null) {
                pasteConflictNames = clashNames
                pasteConflictPane = which
                return@launch
            }
            val requiredBytes = files.fold(0L) { total, file ->
                if (Long.MAX_VALUE - total < file.size) Long.MAX_VALUE else total + file.size
            }
            // Free-space check before queueing a bulk copy, whichever side
            // is the destination. Phone storage and directly-mounted USB/SD
            // expose StatFs; a SAF-only drive may not, in which case we say
            // so instead of guessing, and the worker re-checks per file.
            val destinationVolume = externalVolumes.firstOrNull { volume ->
                ExternalVolumes.isUriOnVolume(destinationRootUri, volume)
            }
            val availableBytes: Long? = withContext(Dispatchers.IO) {
                when {
                    which == Pane.PHONE ->
                        runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath).availableBytes }.getOrNull()
                    destinationRootUri.scheme == "file" ->
                        runCatching { StatFs(destinationRootUri.path ?: "").availableBytes }.getOrNull()
                    destinationVolume != null && destinationVolume.totalBytes > 0L ->
                        destinationVolume.freeBytes
                    else -> null
                }
            }
            if (availableBytes != null) {
                val reserveBytes = 128L * 1024L * 1024L
                val requiredWithReserve = if (requiredBytes > Long.MAX_VALUE - reserveBytes) Long.MAX_VALUE else requiredBytes + reserveBytes
                if (availableBytes <= reserveBytes || requiredBytes > availableBytes - reserveBytes) {
                    message = "Not enough space on ${if (which == Pane.SOURCE) "the USB/SD drive" else "phone storage"} for this batch. " +
                        "Need ${formatBytes(requiredWithReserve)} including safety reserve; available ${formatBytes(availableBytes)}. Nothing was queued. • " +
                        "နေရာမလုံလောက်ပါ။ လိုအပ်တာ ${formatBytes(requiredWithReserve)}၊ ရနိုင်တာ ${formatBytes(availableBytes)}။ ဘာမှ မစရသေးပါ။"
                    return@launch
                }
            }
            // Selected items that contained no files (empty folders are not
            // copied: only files are queued, so empty folders do not appear).
            val emptySources = collectionResults.count { it.getOrDefault(emptyList()).isEmpty() }
            val emptyNote = if (emptySources > 0) {
                " $emptySources selected item(s) contained no files; empty folders are not copied."
            } else ""
            var added = 0
            // One paste = one batch = one completion report.
            val batchId = java.util.UUID.randomUUID().toString()
            val batchLabel = (if (which == Pane.SOURCE) "USB / SD" else "Phone Storage") +
                if (destinationPath.isEmpty()) "" else " / " + destinationPath.joinToString(" / ")
            val usedNames = destinationNames.toMutableSet()
            for (file in files) {
                // Keep both: rename only the clashing top-level files to
                // "name (1).ext" style, unique against the destination.
                var enqueueName = file.name
                if (conflictPolicy == "keepBoth" && file.relativePath.isEmpty() &&
                    file.name.lowercase() in destinationNames
                ) {
                    val dot = file.name.lastIndexOf('.')
                    val stem = if (dot > 0) file.name.substring(0, dot) else file.name
                    val extension = if (dot > 0) file.name.substring(dot) else ""
                    var counter = 1
                    do {
                        enqueueName = "$stem ($counter)$extension"
                        counter++
                    } while (enqueueName.lowercase() in usedNames)
                }
                usedNames.add(enqueueName.lowercase())
                runCatching {
                    TransferQueue.enqueue(
                        context, file.uri, destinationTreeUri,
                        destinationPath + file.relativePath, enqueueName, file.size,
                        moveAfterCopy = move,
                        conflictPolicy = if (conflictPolicy == "replace") "replace" else "skip",
                        batchId = batchId,
                        batchLabel = batchLabel
                    )
                }.onSuccess { added++ }
            }
            if (added > 0) {
                message = "$added of ${files.size} file(s) queued to ${if (which == Pane.SOURCE) "USB / SD" else "Phone Storage"}. Folder structure is preserved; SHA-256 verification runs before finalizing."
                if (added < files.size) {
                    // Never silently drop failures: keep the clipboard so the
                    // user can retry the items that could not be queued.
                    message += " ${files.size - added} file(s) could not be queued; clipboard is preserved so you can try again."
                } else {
                    clipboard = emptyList()
                    clipboardRootUri = null
                    cutMode = false
                }
                if (move) message += " Source files will be deleted only after verified copy completes."
                message += emptyNote
                // Ask once, with a Burmese explanation, so background-copy
                // progress and the completion report can reach the user.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    !notificationRationaleDeclined &&
                    !CopyReports.notificationsAllowed(context)
                ) {
                    showNotificationRationale = true
                }
            } else {
                message = "Could not queue the transfer. Clipboard is preserved; check destination permissions and try again." + emptyNote
            }
            history = TransferQueue.all(context)
        }
    }

    // Create an empty text file in the active pane's current folder, then
    // open it straight in the text editor. Works for internal storage
    // (file:// DocumentFile) and SAF/USB tree folders alike; a read-only
    // or vanished folder fails with a clear message, never a crash.
    fun createTextFileInCurrentFolder(name: String) {
        val pane = activePane
        val folder = (if (pane == Pane.SOURCE) source else phone).stack.lastOrNull()
        if (folder == null) {
            message = "Cannot create text file: open a folder first, then create the file inside it. \u2022 \u1016\u102d\u102f\u1004\u103a\u1010\u1005\u103a\u1001\u102f \u1021\u101b\u1004\u103a\u1016\u103d\u1004\u1037\u103a\u1015\u102b\u104b"
            return
        }
        if (isProtectedInternalUri(folder.uri)) {
            message = "Cannot create text file: Android/data and Android/obb are restricted."
            return
        }
        scope.launch {
            val outcome = withContext(Dispatchers.IO) {
                runCatching {
                    if (!folder.isDirectory) error("The current location is not a folder.")
                    if (!folder.canWrite()) error("This folder is read-only, so a new file cannot be created here.")
                    // Case-insensitive clash check: USB/FAT and many SAF
                    // providers treat "Notes.txt" and "notes.txt" as one name.
                    val clash = folder.listFiles().any { it.name.equals(name, ignoreCase = true) }
                    if (clash) throw IllegalStateException("A file or folder named \"$name\" already exists in this folder.")
                    if (folder.uri.scheme == "file") {
                        val directory = File(folder.uri.path ?: error("Invalid folder path"))
                        val target = File(directory, name)
                        if (!target.createNewFile()) {
                            throw IllegalStateException("Could not create the file. The folder may be read-only or full.")
                        }
                        DocumentFile.fromFile(target)
                    } else {
                        folder.createFile(textMimeTypeForName(name), name)
                            ?: throw IllegalStateException("The storage provider refused to create the file. The folder may be read-only.")
                    }
                }
            }
            outcome.onSuccess { created ->
                val createdName = created.name ?: name
                message = "Text file created: $createdName"
                // Refresh the listing behind the editor. In a category view
                // the stack points at the storage root, so rescanning would
                // replace the category list; leave that list untouched.
                if (categoryFilter == "All") {
                    val latest = if (pane == Pane.SOURCE) source else phone
                    latest.stack.lastOrNull()?.let { scan(pane, it, latest.root ?: it, latest.stack) }
                }
                preview = BrowserItem(
                    created, false, 0L,
                    runCatching { created.lastModified() }.getOrDefault(0L),
                    textMimeTypeForName(createdName)
                )
            }.onFailure { failure ->
                message = "Cannot create text file: ${failure.message ?: "unknown error"} \u2022 \u1005\u102c\u101e\u102c\u1038\u1016\u102d\u102f\u1004\u103a \u1016\u1014\u103a\u1010\u102e\u1038\u103b\u101d\u101b\u1015\u102b\u104b"
            }
        }
    }

    // Every message assignment is visible: show it as a snackbar, keep the
    // last one in File Console, then clear so repeats can show again.
    var snackbarPrimed by remember { mutableStateOf(false) }
    LaunchedEffect(message) {
        if (!snackbarPrimed) {
            snackbarPrimed = true
            consoleMessage = message
            return@LaunchedEffect
        }
        val text = message
        if (text.isBlank()) return@LaunchedEffect
        consoleMessage = text
        snackbarHostState.currentSnackbarData?.dismiss()
        snackbarHostState.showSnackbar(
            text,
            duration = if (text.length > 90) SnackbarDuration.Long else SnackbarDuration.Short
        )
        if (message == text) message = ""
    }

    BackHandler(enabled = preview != null || !homeScreen || selectedTab != 0 || searchExpanded || (if (activePane == Pane.PHONE) phone.stack.size > 1 else source.stack.size > 1) || drawerState.isOpen) {
        when {
            drawerState.isOpen -> scope.launch { drawerState.close() }
            preview != null -> preview = null
            selectedTab != 0 -> selectedTab = 0
            searchExpanded -> { search = ""; searchExpanded = false }
            goBackInPage() -> Unit
            activePane == Pane.PHONE && phone.stack.size > 1 -> navigatePage(Pane.PHONE, phone.stack[phone.stack.lastIndex - 1], phone.root ?: phone.stack.first(), phone.stack.dropLast(1))
            activePane == Pane.SOURCE && source.stack.size > 1 -> navigatePage(Pane.SOURCE, source.stack[source.stack.lastIndex - 1], source.root ?: source.stack.first(), source.stack.dropLast(1))
            !homeScreen -> { homeScreen = true; categoryFilter = "All" }
        }
    }

    val useDarkTheme = themeMode == "Dark" || (themeMode == "System" && isSystemInDarkTheme())
    val accentColor = appAccentColor(accentName)
    // Single theme for the whole app, dialogs included (v0.7.0 design system).
    MaterialTheme(
        colorScheme = AppDesign.colorScheme(useDarkTheme, accentColor),
        typography = AppDesign.Typography,
        shapes = AppDesign.Shapes
    ) {
      ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
          ModalDrawerSheet(Modifier.widthIn(max = 320.dp)) {
            Column(Modifier.fillMaxHeight()) {
              // Professional header: app mark, name, version, live free space.
              Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  ProFolderIcon(size = 54.dp, variant = ProFolderVariant.Normal)
                  Spacer(Modifier.width(14.dp))
                  Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("File Manager", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("PROFESSIONAL PRO \u2022 v0.7.0", style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary, maxLines = 1)
                    Text("Offline \u2022 Local storage \u2022 အင်တာနက်မလို", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                  }
                }
                if (freeBytes > 0L) {
                  Spacer(Modifier.height(14.dp))
                  Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant,
                      modifier = Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                      Icon(Icons.Default.Storage, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                      Spacer(Modifier.width(9.dp))
                      Text("${formatBytes(freeBytes)} free on this phone \u2022 လွတ်နေသည်", style = MaterialTheme.typography.labelMedium,
                          color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                  }
                }
              }
              HorizontalDivider()
              val activeQueueCount = history.count { it.isActive }
              fun closeDrawer() { scope.launch { drawerState.close() } }
              Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                // MAIN lists every removable drive Android reports right
                // now, each with its own Safe Eject button. With no drive
                // plugged in, one USB/SD entry leads to the instructions.
                DrawerSection("MAIN \u2022 အဓိက", buildList {
                  add(DrawerEntry("Home \u2022 ပင်မ", Icons.Default.Home,
                      selected = selectedTab == 0 && homeScreen,
                      onClick = { homeScreen = true; selectedTab = 0; categoryFilter = "All"; search = ""; searchExpanded = false; preview = null; closeDrawer() }))
                  add(DrawerEntry("Phone Storage \u2022 ဖုန်း", Icons.Default.Smartphone,
                      selected = selectedTab == 0 && !homeScreen && activePane == Pane.PHONE,
                      onClick = {
                          selectedTab = 0; activePane = Pane.PHONE; homeScreen = false; categoryFilter = "All"
                          search = ""; searchExpanded = false
                          // Rescan the current folder so the listing is not stale.
                          phone.stack.lastOrNull()?.let { scan(Pane.PHONE, it, phone.root ?: it, phone.stack) }
                          closeDrawer()
                      }))
                  if (externalVolumes.isEmpty()) {
                      add(DrawerEntry("USB / SD (not connected) \u2022 မချိတ်ရသေး", Icons.Default.Usb,
                          selected = selectedTab == 0 && !homeScreen && activePane == Pane.SOURCE,
                          onClick = {
                              selectedTab = 0; activePane = Pane.SOURCE; homeScreen = false; categoryFilter = "All"
                              search = ""; searchExpanded = false
                              refreshExternalVolumes()
                              closeDrawer()
                          }))
                  } else {
                      externalVolumes.forEach { volume ->
                          add(DrawerEntry(
                              label = volume.description +
                                  if (volume.freeBytes > 0L) " \u2022 ${formatBytes(volume.freeBytes)} free" else "",
                              icon = Icons.Default.Usb,
                              selected = selectedTab == 0 && !homeScreen && activePane == Pane.SOURCE &&
                                  sourceVolumeKey()?.equals(volume.uuid, true) == true,
                              onEject = { ejectVolume = volume; closeDrawer() },
                              onClick = { openExternalVolume(volume); closeDrawer() }
                          ))
                      }
                  }
                })
                DrawerSection("MEDIA \u2022 မီဒီယာ", listOf(
                  DrawerEntry("Video Player \u2022 ဗီဒီယို", Icons.Default.VideoLibrary,
                      selected = selectedTab == 5,
                      onClick = { selectedTab = 5; homeScreen = false; closeDrawer() }),
                  DrawerEntry("MP3 Player \u2022 သီချင်း", Icons.Default.LibraryMusic,
                      selected = selectedTab == 6,
                      onClick = { selectedTab = 6; homeScreen = false; closeDrawer() }),
                  DrawerEntry("Converter Center \u2022 ပြောင်းရန်", Icons.Default.Transform,
                      selected = selectedTab == 2,
                      onClick = { converterCategory = "Video"; selectedTab = 2; homeScreen = false; closeDrawer() }),
                  DrawerEntry("Exports \u2022 ထုတ်ထားများ", Icons.Default.FolderSpecial,
                      selected = selectedTab == 8,
                      onClick = { selectedTab = 8; homeScreen = false; closeDrawer() })
                ))
                DrawerSection("TRANSFER \u2022 ကူးပြောင်း", listOf(
                  DrawerEntry("File Console \u2022 ကူးယူမှု", Icons.Default.SwapHoriz,
                      selected = selectedTab == 1,
                      badge = if (activeQueueCount > 0) activeQueueCount.toString() else null,
                      onClick = { selectedTab = 1; closeDrawer() }),
                  DrawerEntry("Pro Transfer \u2022 ပို့ရန်", Icons.Default.Send,
                      selected = selectedTab == 3,
                      onClick = { selectedTab = 3; closeDrawer() })
                ))
                DrawerSection("TOOLS \u2022 ကိရိယာ", listOf(
                  DrawerEntry("Text Editor / New text file", Icons.Default.EditNote,
                      selected = false,
                      onClick = {
                          closeDrawer()
                          val activeStack = (if (activePane == Pane.SOURCE) source else phone).stack
                          when {
                              activeStack.isNotEmpty() -> {
                                  selectedTab = 0; homeScreen = false; newTextFileDialog = true
                              }
                              phone.stack.isNotEmpty() -> {
                                  activePane = Pane.PHONE; selectedTab = 0; homeScreen = false
                                  newTextFileDialog = true
                              }
                              else -> {
                                  selectedTab = 0; homeScreen = true
                                  message = "Open a folder first, then create a text file inside it (menu \u203a New text file)."
                              }
                          }
                      }),
                  DrawerEntry("Storage Analyzer \u2022 စစ်ဆေးရန်", Icons.Default.DonutLarge,
                      selected = selectedTab == 4,
                      onClick = { selectedTab = 4; closeDrawer() }),
                  DrawerEntry("Recycle Bin \u2022 အမှိုက်ပုံး", Icons.Default.Delete,
                      selected = selectedTab == 9,
                      badge = if (recycleBinCount > 0) recycleBinCount.toString() else null,
                      onClick = { selectedTab = 9; homeScreen = false; closeDrawer() })
                ))
              }
              HorizontalDivider()
              NavigationDrawerItem(
                icon = { Icon(Icons.Default.Settings, contentDescription = null) },
                label = { Text("Settings \u2022 ဆက်တင်", maxLines = 1) },
                selected = selectedTab == 7,
                onClick = { selectedTab = 7; homeScreen = false; closeDrawer() },
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
              )
            }
          }
        }
      ) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            containerColor = MaterialTheme.colorScheme.background,
            topBar = {
                val activeState = if (activePane == Pane.PHONE) phone else source
                val browsing = selectedTab == 0 && !homeScreen
                val activePage = layerShortcuts.firstOrNull { it.pane == activePane && it.label == activeLayerLabel }
                val breadcrumbScroll = rememberScrollState()
                LaunchedEffect(activeState.stack, activePane) {
                    if (breadcrumbScroll.maxValue != Int.MAX_VALUE) breadcrumbScroll.animateScrollTo(breadcrumbScroll.maxValue)
                }
                // The folder path is shown exactly once: in the breadcrumb row
                // below. The title/subtitle never repeat it.
                val topTitle = when {
                    selectedTab == 8 -> "Exports"
                    selectedTab == 5 -> "Video Player"
                    selectedTab == 6 -> "MP3 Player"
                    selectedTab == 4 -> "Storage Analyzer"
                    selectedTab == 3 -> "Pro Transfer"
                    selectedTab == 2 -> "Converter Center"
                    selectedTab == 7 -> "Settings"
                    selectedTab == 9 -> "Recycle Bin"
                    selectedTab == 1 -> "File Console"
                    homeScreen -> "File Manager Pro"
                    activePane == Pane.PHONE -> "Phone Storage"
                    else -> "USB / SD"
                }
                val topSubtitle = when {
                    selectedTab == 8 -> "Frame captures \u2022 Converted files \u2022 Received"
                    selectedTab == 5 -> "Browse \u2022 Play \u2022 Resume"
                    selectedTab == 6 -> "Music library \u2022 Playlists \u2022 Audio"
                    selectedTab == 4 -> "Large files \u2022 Duplicate detection"
                    selectedTab == 3 -> "Private device-to-device sharing"
                    selectedTab == 2 -> "File conversion tools"
                    selectedTab == 1 -> "Copy jobs \u2022 Progress \u2022 Reports"
                    selectedTab == 9 -> "Restore deleted phone files"
                    selectedTab == 7 -> "Personalize and manage your app"
                    homeScreen -> "Manage files and storage"
                    activeState.loading -> "Loading\u2026"
                    else -> { val shown = visibleCount(activeState); if (shown != activeState.items.size) "$shown of ${activeState.items.size} items \u2022 Sorted by ${sortBy.lowercase()}" else "${activeState.items.size} items \u2022 Sorted by ${sortBy.lowercase()}" }
                }
                Column(Modifier.statusBarsPadding()) {
                    Surface(color = MaterialTheme.colorScheme.surface, shadowElevation = 3.dp) {
                        Column {
                            Row(
                                Modifier.fillMaxWidth().height(60.dp).padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(onClick = { scope.launch { drawerState.open() } }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Default.Menu, contentDescription = "Open navigation", tint = MaterialTheme.colorScheme.onSurface)
                                }
                                Column(
                                    Modifier.weight(1f).padding(horizontal = 4.dp),
                                    verticalArrangement = Arrangement.spacedBy(1.dp)
                                ) {
                                    Text(topTitle, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text(topSubtitle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                                        overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelMedium)
                                }
                                if (selectedTab == 0) {
                                    Box {
                                        IconButton(onClick = { viewMenuExpanded = true }, modifier = Modifier.size(48.dp)) {
                                            Icon(Icons.Default.Sort, contentDescription = "Sort and view options", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        if (viewMenuExpanded) {
                                            SortViewDialog(
                                                sortBy = sortBy,
                                                onSortByChange = { sortBy = it },
                                                sortAscending = sortAscending,
                                                onSortAscendingChange = { sortAscending = it },
                                                foldersFirst = foldersFirst,
                                                onFoldersFirstChange = { foldersFirst = it },
                                                viewStyle = viewStyle,
                                                onViewStyleChange = { style -> viewStyle = style; gridMode = style.endsWith("icons") },
                                                showThumbnails = showThumbnails,
                                                onShowThumbnailsChange = { showThumbnails = it },
                                                onDismiss = { viewMenuExpanded = false }
                                            )
                                        }
                                    }
                                }
                                IconButton(onClick = { globalSearchOpen = true }, modifier = Modifier.size(48.dp)) {
                                    Icon(Icons.Default.Search, contentDescription = "Search all files", tint = MaterialTheme.colorScheme.primary)
                                }
                                Box {
                                    IconButton(onClick = { overflowExpanded = true }, modifier = Modifier.size(48.dp)) {
                                        Icon(Icons.Default.MoreVert, contentDescription = "More options", tint = MaterialTheme.colorScheme.onSurface)
                                    }
                                    DropdownMenu(expanded = overflowExpanded, onDismissRequest = { overflowExpanded = false }) {
                                        DropdownMenuItem(
                                            text = { Text("Home \u2022 ပင်မ") },
                                            leadingIcon = { Icon(Icons.Default.Home, null) },
                                            enabled = !(homeScreen && selectedTab == 0),
                                            onClick = {
                                                overflowExpanded = false
                                                homeScreen = true; selectedTab = 0; categoryFilter = "All"
                                                search = ""; searchExpanded = false; preview = null
                                            }
                                        )
                                        if (selectedTab == 0) {
                                            DropdownMenuItem(
                                                text = { Text("New page \u2022 စာမျက်နှာအသစ်") },
                                                leadingIcon = { Icon(Icons.Default.Add, null) },
                                                onClick = {
                                                    overflowExpanded = false
                                                    if (layerShortcuts.size >= 8) {
                                                        message = "Maximum 8 pages are supported. Close a page before opening another."
                                                    } else {
                                                        val fallbackRoot = DocumentFile.fromFile(Environment.getExternalStorageDirectory())
                                                        val pageRoot = phone.root ?: fallbackRoot
                                                        val nextNumber = (layerShortcuts.mapNotNull { it.label.removePrefix("Page ").toIntOrNull() }.maxOrNull() ?: 0) + 1
                                                        val page = LayerShortcut(Pane.PHONE, pageRoot, pageRoot, listOf(pageRoot), "Page $nextNumber", isHome = true)
                                                        layerShortcuts = layerShortcuts + page
                                                        activePane = Pane.PHONE
                                                        activeLayerLabel = page.label
                                                        homeScreen = true
                                                        categoryFilter = "All"
                                                        search = ""
                                                        searchExpanded = false
                                                        message = "${page.label} opened at Home. Choose Phone Storage or USB / OTG Storage."
                                                    }
                                                }
                                            )
                                        }
                                        if (browsing) {
                                            // Page-history navigation lives here now that the
                                            // two arrow buttons are gone from the top bar.
                                            DropdownMenuItem(
                                                text = { Text("Back in page history") },
                                                leadingIcon = { Icon(Icons.Default.ArrowBack, null) },
                                                enabled = activePage?.backStack?.isNotEmpty() == true,
                                                onClick = { overflowExpanded = false; goBackInPage() }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Forward in page history") },
                                                leadingIcon = { Icon(Icons.Default.ArrowForward, null) },
                                                enabled = activePage?.forwardStack?.isNotEmpty() == true,
                                                onClick = { overflowExpanded = false; goForwardInPage() }
                                            )
                                            HorizontalDivider()
                                            DropdownMenuItem(
                                                text = { Text("New folder \u2022 Folder အသစ်") },
                                                leadingIcon = { Icon(Icons.Default.FolderOpen, null) },
                                                onClick = { overflowExpanded = false; newFolderName = ""; newFolderError = null; newFolderDialog = true }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("New text file \u2022 စာဖိုင်အသစ်") },
                                                leadingIcon = { Icon(Icons.Default.NoteAdd, null) },
                                                onClick = { overflowExpanded = false; newTextFileDialog = true }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Refresh \u2022 ပြန်စစ်ရန်") },
                                                leadingIcon = { Icon(Icons.Default.Refresh, null) },
                                                onClick = {
                                                    overflowExpanded = false
                                                    activeState.stack.lastOrNull()?.let { scan(activePane, it, activeState.root ?: it, activeState.stack) }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Search this folder \u2022 ရှာရန်") },
                                                leadingIcon = { Icon(Icons.Default.Search, null) },
                                                onClick = { overflowExpanded = false; searchExpanded = true; search = "" }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (favoritesOnly) "Show all files \u2022 အားလုံး" else "Favorites only \u2022 အကြိုက်ဆုံး") },
                                                leadingIcon = { Icon(Icons.Default.Star, null) },
                                                onClick = {
                                                    overflowExpanded = false
                                                    favoritesOnly = !favoritesOnly
                                                    message = if (favoritesOnly) "Showing favorite files only." else "Showing all files."
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (showHiddenSystemFiles) "Hide hidden/system files" else "Show hidden/system files") },
                                                leadingIcon = { Icon(if (showHiddenSystemFiles) Icons.Default.VisibilityOff else Icons.Default.Visibility, null) },
                                                onClick = {
                                                    overflowExpanded = false
                                                    showHiddenSystemFiles = !showHiddenSystemFiles
                                                    message = if (showHiddenSystemFiles) "Hidden/system files are now visible." else "Hidden/system files are hidden."
                                                }
                                            )
                                            if (search.isNotBlank()) {
                                                DropdownMenuItem(
                                                    text = { Text("Clear search \u2022 ရှာဖွေမှု ရှင်းရန်") },
                                                    leadingIcon = { Icon(Icons.Default.Close, null) },
                                                    onClick = { overflowExpanded = false; search = ""; searchExpanded = false; message = "Search cleared." }
                                                )
                                            }
                                        }
                                        if (selectedTab != 1) {
                                            HorizontalDivider()
                                            DropdownMenuItem(
                                                text = { Text("File Console \u2022 ကူးယူမှု") },
                                                leadingIcon = { Icon(Icons.Default.SwapHoriz, null) },
                                                onClick = { overflowExpanded = false; selectedTab = 1 }
                                            )
                                        }
                                    }
                                }
                            }
                            // The ONE location indicator (portrait browsing): tappable
                            // breadcrumb. In landscape each pane header shows its own
                            // path instead, so this row is hidden there.
                            if (browsing && !landscape) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .horizontalScroll(breadcrumbScroll)
                                        .padding(horizontal = 10.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                                ) {
                                    Row(
                                        Modifier.heightIn(min = 40.dp)
                                            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(percent = 50))
                                            .clickable(enabled = activeState.stack.size > 1) {
                                                val root = activeState.stack.first()
                                                navigatePage(activePane, root, activeState.root ?: root, listOf(root))
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(if (activePane == Pane.PHONE) Icons.Default.Smartphone else Icons.Default.Usb,
                                            null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(if (activePane == Pane.PHONE) "Phone \u2022 ဖုန်း" else "USB / SD", color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                                    }
                                    activeState.stack.drop(1).forEachIndexed { droppedIndex, folder ->
                                        val index = droppedIndex + 1
                                        val isCurrent = index == activeState.stack.lastIndex
                                        Text("\u203a", color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.padding(horizontal = 2.dp))
                                        Text(
                                            folder.name ?: "Folder",
                                            color = if (isCurrent) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                            maxLines = 1,
                                            modifier = Modifier
                                                .heightIn(min = 40.dp)
                                                .background(
                                                    if (isCurrent) MaterialTheme.colorScheme.primaryContainer else Color.Transparent,
                                                    RoundedCornerShape(percent = 50)
                                                )
                                                .clickable(enabled = !isCurrent) {
                                                    navigatePage(activePane, folder, activeState.root ?: folder, activeState.stack.take(index + 1))
                                                }
                                                .padding(horizontal = 12.dp, vertical = 10.dp)
                                        )
                                    }
                                    if (activeState.stack.isEmpty()) {
                                        Text(if (activePane == Pane.PHONE) "No folder open yet" else "No drive selected yet",
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            style = MaterialTheme.typography.labelMedium, maxLines = 1,
                                            modifier = Modifier.padding(start = 8.dp))
                                    }
                                }
                            }
                            // Open-pages strip: pages only, never the current path.
                            if (browsing && layerShortcuts.isNotEmpty()) {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceVariant)
                                        .heightIn(min = 48.dp)
                                        .horizontalScroll(rememberScrollState())
                                        .padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        Modifier.background(MaterialTheme.colorScheme.surface, MaterialTheme.shapes.small)
                                            .padding(horizontal = 7.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Layers, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text("PAGES \u2022 စာမျက်နှာ", color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
                                    }
                                    layerShortcuts.forEachIndexed { pageIndex, shortcut ->
                                        val selected = shortcut.pane == activePane && shortcut.label == activeLayerLabel
                                        Row(
                                            Modifier.background(
                                                if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                                MaterialTheme.shapes.small
                                            ).padding(start = 8.dp, end = 2.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Row(
                                                Modifier.clickable {
                                                    activePane = shortcut.pane
                                                    activeLayerLabel = shortcut.label
                                                    homeScreen = shortcut.isHome; selectedTab = 0; categoryFilter = "All"
                                                    search = ""; searchExpanded = false
                                                    if (!shortcut.isHome) scan(shortcut.pane, shortcut.folder, shortcut.root, shortcut.stack, shortcut.label)
                                                }.padding(vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Icon(if (shortcut.pane == Pane.SOURCE) Icons.Default.Usb else Icons.Default.Folder, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Column {
                                                    Text(shortcut.label, color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                                                    Text(if (shortcut.isHome) "Home \u2022 Choose storage" else (shortcut.folder.name ?: "Folder"), color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelSmall)
                                                }
                                            }
                                            IconButton(
                                                onClick = {
                                                    // Remove only the tapped tab by index. Data-class equality can match
                                                    // two tabs that point at the same folder and accidentally close both.
                                                    val remaining = removePageAtIndex(layerShortcuts, pageIndex)
                                                    layerShortcuts = remaining
                                                    if (selected) {
                                                        if (remaining.isNotEmpty()) {
                                                            val next = remaining[minOf(pageIndex, remaining.lastIndex)]
                                                            activePane = next.pane
                                                            activeLayerLabel = next.label
                                                            homeScreen = next.isHome
                                                            selectedTab = 0
                                                            if (!next.isHome) scan(next.pane, next.folder, next.root, next.stack, next.label)
                                                        } else {
                                                            activeLayerLabel = ""
                                                            homeScreen = true
                                                        }
                                                    }
                                                },
                                                modifier = Modifier.size(40.dp)
                                            ) {
                                                Icon(Icons.Default.Close, contentDescription = "Close page", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(16.dp))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            bottomBar = {
                if (preview == null) {
                    MiniPlayerBar(onOpen = { uri, _, _ ->
                        val document = DocumentFile.fromSingleUri(context, uri)
                        if (document != null) {
                            previewQueue = emptyList()
                            preview = BrowserItem(
                                document, false,
                                runCatching { document.length() }.getOrDefault(0L),
                                runCatching { document.lastModified() }.getOrDefault(0L),
                                document.type
                            )
                        }
                    })
                }
            },
        ) { padding ->
            if (selectedTab == 7) {
                AppSettingsScreen(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    themeMode = themeMode,
                    onThemeModeChange = { value -> themeMode = value; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putString("theme_mode", value).apply() },
                    accentName = accentName,
                    onAccentChange = { value -> accentName = value; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putString("accent_name", value).apply() },
                    gridMode = gridMode,
                    onGridModeChange = { value -> gridMode = value; viewStyle = if (value) "Medium icons" else "List"; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putString("view_style", viewStyle).apply() },
                    showThumbnails = showThumbnails,
                    onThumbnailsChange = { value -> showThumbnails = value; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putBoolean("show_video_thumbnails", value).apply() },
                    showHiddenFiles = showHiddenSystemFiles,
                    onShowHiddenFilesChange = { value -> showHiddenSystemFiles = value; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putBoolean("show_hidden_system_files", value).apply() },
                    confirmBeforeDelete = confirmBeforeDelete,
                    onConfirmBeforeDeleteChange = { value -> confirmBeforeDelete = value; context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putBoolean("confirm_before_delete", value).apply() }
                )
            } else if (selectedTab == 5 || selectedTab == 6) {
                MediaLibraryScreen(
                    mediaType = if (selectedTab == 5) MediaLibraryType.VIDEO else MediaLibraryType.AUDIO,
                    modifier = Modifier.fillMaxSize().padding(padding),
                    onOpen = { entry, queue ->
                        val document = DocumentFile.fromSingleUri(context, entry.uri)
                        if (document != null) {
                            previewQueue = queue.map { it.uri to it.name }
                            preview = BrowserItem(document, false, entry.size, entry.modified, entry.mime)
                        } else message = "Unable to open this media file."
                    },
                    onRequestAccess = { requestAllFilesAccess() },
                    refreshSignal = mediaLibraryRefreshSignal
                )
            } else if (selectedTab == 4) {
                StorageAnalyzerScreen(Modifier.fillMaxSize().padding(padding))
            } else if (selectedTab == 3) {
                ProTransferCenter(Modifier.fillMaxSize().padding(padding))
            } else if (selectedTab == 8) {
                ExportsHubScreen(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    onOpenFile = { uri, name, size, mime ->
                        val document = DocumentFile.fromSingleUri(context, uri)
                        if (document != null) {
                            previewQueue = emptyList()
                            preview = BrowserItem(document, false, size, 0L, mime)
                        } else message = "Unable to open this exported file."
                    }
                )
            } else if (selectedTab == 2) {
                ConverterCenter(Modifier.fillMaxSize().padding(padding), converterCategory)
            } else if (selectedTab == 9) {
                RecycleBinScreen(
                    modifier = Modifier.fillMaxSize().padding(padding),
                    onMessage = { message = it }
                )
            } else if (selectedTab == 1) {
                // File Console: transfer queue/history with a direction-aware
                // header. The dual-pane browser itself lives on the browsing
                // screen (landscape = USB + Phone side by side).
                LazyColumn(Modifier.fillMaxSize().padding(padding).padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        val activeJobs = history.filter { it.isActive }
                        val completedJobs = history.count { it.state == "Completed" }
                        val failedJobs = history.count { it.state in setOf("Failed", "Skipped") }
                        ElevatedCard(
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(20.dp),
                            colors = CardDefaults.elevatedCardColors(containerColor = MaterialTheme.colorScheme.surface),
                            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 3.dp)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer, modifier = Modifier.size(48.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.onPrimaryContainer, modifier = Modifier.size(27.dp))
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("File Console", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                        Text(
                                            if (activePane == Pane.SOURCE) "USB / SD \u2192 Phone" else "Phone \u2192 USB / SD",
                                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                    if (activeJobs.isNotEmpty()) {
                                        Surface(shape = RoundedCornerShape(percent = 50), color = MaterialTheme.colorScheme.primary) {
                                            Text("${activeJobs.size} ACTIVE", color = Color.White, style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp))
                                        }
                                    }
                                }
                                // Source / destination chips; tapping one makes it the active pane.
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val consoleVolume = externalVolumes.firstOrNull()
                                    FilterChip(
                                        selected = activePane == Pane.SOURCE,
                                        onClick = {
                                            if (source.root == null && consoleVolume != null) openExternalVolume(consoleVolume)
                                            else activePane = Pane.SOURCE
                                        },
                                        label = {
                                            Text(
                                                when {
                                                    consoleVolume != null -> consoleVolume.description
                                                    source.root != null -> "USB / SD"
                                                    else -> "USB / SD (not connected)"
                                                }
                                            )
                                        },
                                        leadingIcon = { Icon(Icons.Default.Usb, null, modifier = Modifier.size(16.dp)) }
                                    )
                                    if (consoleVolume != null) {
                                        IconButton(onClick = { ejectVolume = consoleVolume }, modifier = Modifier.size(48.dp)) {
                                            Icon(
                                                Icons.Default.Eject,
                                                contentDescription = "Safe eject / လုံခြုံစွာ ထုတ်ရန်",
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(20.dp)
                                            )
                                        }
                                    }
                                    Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                    FilterChip(
                                        selected = activePane == Pane.PHONE,
                                        onClick = { activePane = Pane.PHONE },
                                        label = { Text("Phone storage") },
                                        leadingIcon = { Icon(Icons.Default.Smartphone, null, modifier = Modifier.size(16.dp)) }
                                    )
                                }
                                if (clipboard.isNotEmpty()) {
                                    Text(
                                        "${clipboard.size} item(s) staged to ${if (cutMode) "move (cut)" else "copy"} \u2014 open a folder and paste.",
                                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary
                                    )
                                }
                                // Queue summary tiles.
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    listOf(
                                        Triple("Active", activeJobs.size.toString(), MaterialTheme.colorScheme.primary),
                                        Triple("Completed", completedJobs.toString(), Color(0xFF1E9E5A)),
                                        Triple("Failed", failedJobs.toString(), MaterialTheme.colorScheme.error)
                                    ).forEach { (label, value, color) ->
                                        Surface(
                                            Modifier.weight(1f),
                                            shape = RoundedCornerShape(14.dp),
                                            color = MaterialTheme.colorScheme.surfaceVariant
                                        ) {
                                            Column(Modifier.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = color)
                                                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            }
                                        }
                                    }
                                }
                                Text("Active data: ${formatBytes(activeJobs.sumOf { it.size })}", style = MaterialTheme.typography.labelMedium)
                                Text(consoleMessage.ifBlank { message }, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    if (copyReports.isNotEmpty()) {
                        item(key = "copy-reports-header") {
                            Text(
                                "Copy reports \u2022 \u1000\u1030\u1038\u101a\u1030\u1019\u103e\u102f \u1021\u1005\u102e\u101b\u1004\u103a\u1001\u1036\u1005\u102c",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                        }
                        items(copyReports, key = { "report-" + it.batchId }) { report ->
                            ElevatedCard(
                                Modifier.fillMaxWidth().clickable { reportDialog = report },
                                shape = RoundedCornerShape(16.dp),
                                colors = CardDefaults.elevatedCardColors(
                                    containerColor = if (report.allSucceeded)
                                        MaterialTheme.colorScheme.surface
                                    else MaterialTheme.colorScheme.errorContainer
                                ),
                                elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
                            ) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            if (report.allSucceeded) Icons.Default.CheckCircle else Icons.Default.Warning,
                                            null,
                                            tint = if (report.allSucceeded) Color(0xFF1E9E5A)
                                                else MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            "\u1021\u1031\u102c\u1004\u103a ${report.succeeded}/${report.total} \u2022 Succeeded ${report.succeeded} of ${report.total}",
                                            Modifier.weight(1f),
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            java.text.SimpleDateFormat("dd MMM HH:mm", java.util.Locale.US)
                                                .format(java.util.Date(report.finishedAt)),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Text(
                                        buildString {
                                            append(report.destinationLabel)
                                            append(" \u2022 ${formatBytes(report.copiedBytes)} copied")
                                            if (report.failed > 0) append(" \u2022 \u1000\u103b\u1014\u103a ${report.failed} failed")
                                            if (report.skipped > 0) append(" \u2022 \u1000\u103b\u1031\u102c\u103a ${report.skipped} skipped")
                                            if (report.cancelled > 0) append(" \u2022 \u101b\u1015\u103a ${report.cancelled} cancelled")
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { reportDialog = report }) {
                                            Text("View report \u2022 \u1021\u1005\u102e\u101b\u1004\u103a\u1001\u1036\u1005\u102c \u1000\u103c\u100a\u103a\u1037\u101b\u1014\u103a")
                                        }
                                        if (report.failures.isNotEmpty()) {
                                            TextButton(onClick = {
                                                val queued = TransferQueue.retryFailed(
                                                    context,
                                                    report.failures.map { it.jobId },
                                                    report.destinationLabel
                                                )
                                                message = if (queued > 0) {
                                                    "Retrying $queued failed file(s) only \u2022 \u1000\u103b\u1014\u103a\u1010\u102c\u1010\u103d\u1031\u1000\u102d\u102f\u1015\u1032 Retry \u101c\u102f\u1015\u103a\u1014\u1031\u1015\u103c\u102e"
                                                } else {
                                                    "Nothing to retry \u2014 those files may already have been retried."
                                                }
                                                history = TransferQueue.all(context)
                                            }) { Text("Retry failed only") }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    items(history, key = { it.id }) { job ->
                        ElevatedCard(
                            Modifier.fillMaxWidth().clickable { details = job },
                            shape = RoundedCornerShape(16.dp),
                            elevation = CardDefaults.elevatedCardElevation(defaultElevation = 1.dp)
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) { Text(job.fileName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold); AssistChip(onClick = { details = job }, label = { Text(job.state) }) }
                                LinearProgressIndicator(progress = { job.progress.coerceIn(0,100) / 100f }, modifier = Modifier.fillMaxWidth())
                                Text("${job.progress}% \u2022 ${formatBytes(job.size)} \u2022 ${job.message}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (job.state == "Queued" || job.state == "Running") {
                                        TextButton(onClick = {
                                            if (TransferQueue.pause(context, job)) {
                                                CopyReports.postPausedNotification(context, job)
                                            }
                                            history = TransferQueue.all(context)
                                        }) { Text("Pause \u2022 \u1001\u100f\u101b\u1015\u103a") }
                                    }
                                    if (job.state == "Paused") {
                                        TextButton(onClick = {
                                            if (TransferQueue.resume(context, job)) {
                                                CopyReports.cancelPausedNotification(context)
                                            }
                                            history = TransferQueue.all(context)
                                        }) { Text("Resume \u2022 \u1006\u1000\u103a\u1000\u1030\u1038") }
                                    }
                                    if (job.state in setOf("Queued", "Running", "Paused")) {
                                        TextButton(onClick = {
                                            TransferQueue.cancel(context, job)
                                            CopyReports.cancelPausedNotification(context)
                                            CopyReports.maybeFinalize(context)
                                            history = TransferQueue.all(context)
                                            copyReports = CopyReports.all(context)
                                        }) { Text("Cancel") }
                                    }
                                    if (job.state in setOf("Failed","Interrupted","Cancelled","Skipped")) {
                                        TextButton(onClick = { TransferQueue.retry(context, job); history = TransferQueue.all(context) }) { Text("Retry") }
                                    }
                                }
                            }
                        }
                    }
                    if (history.isEmpty()) item {
                        Card(
                            Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(36.dp))
                                Text("No transfers yet.", style = MaterialTheme.typography.titleSmall)
                                Text("Copy or cut files between USB / SD and Phone storage and the jobs will appear here.",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            } else if (homeScreen) {
                val stats = remember { runCatching { StatFs(Environment.getExternalStorageDirectory().absolutePath) }.getOrNull() }
                // Read capacity from one volume; /data free space is not interchangeable
                // with shared-storage capacity and previously caused used > total displays.
                val totalBytes = stats?.totalBytes ?: 0L
                val availableBytes = stats?.availableBytes?.coerceAtMost(totalBytes) ?: 0L
                val usedBytes = (totalBytes - availableBytes).coerceAtLeast(0L)
                Column(Modifier.fillMaxSize().padding(padding).then(pageSwipeModifier()).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (layerShortcuts.isNotEmpty()) {
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            layerShortcuts.forEach { page ->
                                val selected = page.pane == activePane && page.label == activeLayerLabel
                                Surface(color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.large, modifier = Modifier.clickable {
                                    activePane = page.pane
                                    activeLayerLabel = page.label
                                    homeScreen = page.isHome
                                    selectedTab = 0
                                    categoryFilter = "All"
                                    search = ""; searchExpanded = false
                                    if (!page.isHome) scan(page.pane, page.folder, page.root, page.stack, page.label)
                                }) {
                                    Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(if (page.isHome) Icons.Default.Home else if (page.pane == Pane.SOURCE) Icons.Default.Usb else Icons.Default.Folder, null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(5.dp))
                                        Text(page.label, style = MaterialTheme.typography.labelMedium)
                                    }
                                }
                            }
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                        !Environment.isExternalStorageManager() && phone.root == null
                    ) {
                        Card(
                            Modifier.fillMaxWidth(),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                        ) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Allow phone files access \u2022 ဖုန်း file များ ခွင့်ပြုရန်",
                                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text("Grant All files access so Internal Storage folders appear here. " +
                                    "Settings opens only when you tap the button. \u2022 " +
                                    "Internal Storage folder များ ပေါ်ရန် All files access ခွင့်ပြုပါ။ " +
                                    "ခလုတ်နှိပ်မှသာ Settings ပွင့်ပါမည်။",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Button(onClick = { requestAllFilesAccess() }, modifier = Modifier.fillMaxWidth()) {
                                    Text("Grant access \u2022 ခွင့်ပြုရန်")
                                }
                                TextButton(onClick = { phonePicker.launch(null) }) {
                                    Text("Choose a folder instead (limited) \u2022 Folder ရွေးရန်")
                                }
                            }
                        }
                    }
                    // Exports hub: always the very first entry on Home.
                    Card(Modifier.fillMaxWidth().clickable { selectedTab = 8; homeScreen = false },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            ProFolderIcon(size = 64.dp, variant = ProFolderVariant.Exports)
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Exports \u2022 ထုတ်ထားများ", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                Text("Frame captures • Converted files • Received files",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (pinnedFolders.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.PushPin, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(7.dp))
                            Text("Pinned folders \u2022 အပေါ်တင်ထားများ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        }
                        pinnedFolders.forEach { pin ->
                            val exists = remember(pin.uri) { PinnedFolderStore.resolve(context, pin) != null }
                            PinnedFolderRow(
                                pin = pin,
                                exists = exists,
                                onOpen = { openPinnedFolder(pin) },
                                onUnpin = {
                                    pinnedFolders = pinnedFolders.filterNot { it.uri == pin.uri }
                                    PinnedFolderStore.save(context, pinnedFolders)
                                    message = "Unpinned ${pin.name}."
                                }
                            )
                        }
                    }
                    Text("Storage \u2022 သိုလှောင်မှု", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 4.dp))
                    Card(Modifier.fillMaxWidth().clickable {
                        homeScreen = false; categoryFilter = "All"; activePane = Pane.PHONE; search = ""; searchExpanded = false
                        layerShortcuts = layerShortcuts.map {
                            if (it.label == activeLayerLabel) {
                                if (it.pane != Pane.PHONE) {
                                    it.copy(pane = Pane.PHONE, isHome = false, backStack = emptyList(), forwardStack = emptyList())
                                } else it.copy(pane = Pane.PHONE, isHome = false)
                            } else it
                        }
                        if (phone.root == null) requestAllFilesAccess() else phone.root?.let { scan(Pane.PHONE, it, it, listOf(it)) }
                    }, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.Smartphone, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(34.dp))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("Internal Storage \u2022 ဖုန်းအတွင်း", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
                                    Text("Phone storage \u2022 ဖုန်း storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (totalBytes > 0L) {
                                LinearProgressIndicator(progress = { (usedBytes.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                                Text("${formatBytes(usedBytes)} used • ${formatBytes(availableBytes)} free of ${formatBytes(totalBytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            } else Text("Tap to open phone files", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                    // One card per removable drive Android currently reports
                    // (USB OTG stick / SD card), appearing live on plug-in.
                    if (externalVolumes.isEmpty()) {
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.fillMaxWidth().padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                                ProFolderIcon(size = 52.dp, variant = ProFolderVariant.Usb)
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text("USB / OTG Storage", style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        "No USB/SD drive detected. Plug the stick into the phone; it will appear here automatically. " +
                                            "If it does not, check the phone's OTG/storage notification first. • " +
                                            "USB/SD drive မတွေ့သေးပါ။ Stick ထိုးလိုက်ရင် ဒီမှာ အလိုအလျောက် ပေါ်လာပါမယ်။ " +
                                            "မပေါ်ရင် ဖုန်းရဲ့ OTG/storage အသိပေးချက်ကို အရင်စစ်ပါ။",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    TextButton(onClick = {
                                        pendingVolumeUuid = null
                                        runCatching { sourcePicker.launch(null) }
                                    }) { Text("Select drive manually / ကိုယ်တိုင် ရွေးရန်") }
                                }
                            }
                        }
                    } else {
                        externalVolumes.forEach { volume ->
                            val attached = sourceVolumeKey()?.equals(volume.uuid, true) == true &&
                                source.root != null
                            Card(Modifier.fillMaxWidth().clickable { openExternalVolume(volume) }) {
                                Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        ProFolderIcon(size = 52.dp, variant = ProFolderVariant.Usb)
                                        Spacer(Modifier.width(12.dp))
                                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                            Text(volume.description, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                when {
                                                    attached -> "Connected \u2022 Tap to browse \u2022 ချိတ်ဆက်ထားသည်၊ နှိပ်ဖွင့်ပါ"
                                                    volume.readOnly -> "Connected (read-only) \u2022 Tap to browse"
                                                    else -> "Connected \u2022 Tap once and Allow to browse \u2022 တစ်ခါနှိပ်ပြီး Allow ပေးပါ"
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        IconButton(onClick = { ejectVolume = volume }, modifier = Modifier.size(48.dp)) {
                                            Icon(
                                                Icons.Default.Eject,
                                                contentDescription = "Safe eject / လုံခြုံစွာ ထုတ်ရန်",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Icon(Icons.Default.ChevronRight, null)
                                    }
                                    if (volume.totalBytes > 0L) {
                                        val used = (volume.totalBytes - volume.freeBytes).coerceAtLeast(0L)
                                        LinearProgressIndicator(
                                            progress = { (used.toFloat() / volume.totalBytes.toFloat()).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        Text(
                                            "${formatBytes(used)} used \u2022 ${formatBytes(volume.freeBytes)} free of ${formatBytes(volume.totalBytes)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Text("Tools \u2022 ကိရိယာများ", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Card(Modifier.fillMaxWidth().clickable { converterCategory = "Video"; selectedTab = 2; homeScreen = false },
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                        Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f), modifier = Modifier.size(52.dp)) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Transform, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                }
                            }
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text("Converter Center \u2022 ပြောင်းရန်", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Video • Audio • Picture • PDF — convert in batches, exports saved to Exports folder",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(padding).then(pageSwipeModifier()), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                            if (activePane == Pane.PHONE && phone.root == null) {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Show phone files inside Pro File Manager", style = MaterialTheme.typography.titleSmall)
                                Text(
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) "Grant All files access in Android Settings. After returning, Internal Storage folders will appear here."
                                    else if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) "Grant Read and Write storage permission so this app can list your internal files."
                                    else "Android 10 restricts full-storage access. Choose a folder once; its contents will then appear inside this app.",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Button(onClick = { requestAllFilesAccess() }, modifier = Modifier.fillMaxWidth()) { Text("Grant / Open Internal Storage \u2022 ခွင့်ပြုရန်") }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    TextButton(onClick = { phonePicker.launch(null) }) { Text("Choose a folder instead (limited access) \u2022 Folder ရွေးရန်") }
                                }
                            }
                        }
                    }
                    if (activePane == Pane.SOURCE && source.root == null) {
                        Card(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp)) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (externalVolumes.isEmpty()) {
                                    Text("No USB/SD drive detected", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                    Text(
                                        "Plug the stick into the phone — it appears here automatically, no restart needed. " +
                                            "If the phone's own file app sees it but this app does not, pull the stick out, wait a few seconds, and plug it in again. • " +
                                            "Stick ကို ဖုန်းထဲ ထိုးလိုက်ပါ — ဒီမှာ အလိုအလျောက် ပေါ်လာပါမယ်၊ app ပြန်ဖွင့်စရာ မလိုပါ။ " +
                                            "ဖုန်း မူရင်း app မှာ ပေါ်ပြီး ဒီမှာ မပေါ်ရင် stick ကို ဖြုတ်၊ ခဏစောင့်ပြီး ပြန်ထိုးကြည့်ပါ။",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    OutlinedButton(onClick = {
                                        pendingVolumeUuid = null
                                        runCatching { sourcePicker.launch(null) }
                                    }, modifier = Modifier.fillMaxWidth()) {
                                        Text("Select drive manually / ကိုယ်တိုင် ရွေးရန်")
                                    }
                                } else {
                                    externalVolumes.forEach { volume ->
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Icon(Icons.Default.Usb, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                                            Spacer(Modifier.width(10.dp))
                                            Column(Modifier.weight(1f)) {
                                                Text(volume.description, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                                Text(
                                                    if (volume.freeBytes > 0L) "Connected \u2022 ${formatBytes(volume.freeBytes)} free" else "Connected",
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            IconButton(onClick = { ejectVolume = volume }, modifier = Modifier.size(48.dp)) {
                                                Icon(Icons.Default.Eject, contentDescription = "Safe eject / လုံခြုံစွာ ထုတ်ရန်", tint = MaterialTheme.colorScheme.primary)
                                            }
                                            Button(onClick = { openExternalVolume(volume) }) {
                                                Text("Open / ဖွင့်ရန်")
                                            }
                                        }
                                    }
                                    Text(
                                        "First time only: Android asks you to Allow this drive once; after that it opens directly. • " +
                                            "ပထမတစ်ခါပဲ Allow ပေးရပါမယ်။ နောက်ပိုင်း တန်းပွင့်ပါမယ်။",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                    if (favoritesOnly) {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                            InputChip(
                                selected = true,
                                onClick = { favoritesOnly = false; message = "Showing all files. \u2022 အားလုံး ပြနေပါသည်။" },
                                label = { Text("Favorites only \u2022 အကြိုက်ဆုံးများသာ") },
                                leadingIcon = { Icon(Icons.Default.Star, null, modifier = Modifier.size(16.dp)) },
                                trailingIcon = { Icon(Icons.Default.Close, contentDescription = "Show all files", modifier = Modifier.size(16.dp)) }
                            )
                        }
                    }
                    if (searchExpanded) OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search this folder \u2022 ရှာရန်") }, leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { IconButton(onClick = { search = ""; searchExpanded = false }) { Icon(Icons.Default.Close, "Close search") } })
                    if (clipboard.isNotEmpty()) {
                        Surface(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.primaryContainer) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(if (cutMode) Icons.Default.ContentCut else Icons.Default.ContentCopy, null,
                                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text("${clipboard.size} item(s) staged to ${if (cutMode) "move (cut)" else "copy"}",
                                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    TextButton(onClick = { clipboard = emptyList(); clipboardRootUri = null; cutMode = false }) { Text("Clear") }
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    if (phone.stack.isNotEmpty()) {
                                        Button(onClick = { pasteTo(Pane.PHONE) }, modifier = Modifier.weight(1f)) { Text("Paste to Phone \u2022 ဖုန်းသို့", maxLines = 1) }
                                    }
                                    if (source.stack.isNotEmpty()) {
                                        OutlinedButton(onClick = { pasteTo(Pane.SOURCE) }, modifier = Modifier.weight(1f)) { Text("Paste to USB / SD \u2022 USB သို့", maxLines = 1) }
                                    }
                                }
                            }
                        }
                    }
                    if (landscape) {
                        // File Console direction bar (dual-pane landscape).
                        Surface(
                            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant
                        ) {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(8.dp))
                                Text("File Console", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Spacer(Modifier.width(10.dp))
                                FilterChip(
                                    selected = activePane == Pane.SOURCE,
                                    onClick = { activePane = Pane.SOURCE },
                                    label = { Text("USB / SD") },
                                    leadingIcon = { Icon(Icons.Default.Usb, null, modifier = Modifier.size(15.dp)) }
                                )
                                Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 4.dp).size(16.dp))
                                FilterChip(
                                    selected = activePane == Pane.PHONE,
                                    onClick = { activePane = Pane.PHONE },
                                    label = { Text("Phone") },
                                    leadingIcon = { Icon(Icons.Default.Smartphone, null, modifier = Modifier.size(15.dp)) }
                                )
                                Spacer(Modifier.weight(1f))
                                Text(
                                    if (clipboard.isNotEmpty()) "${clipboard.size} staged to ${if (cutMode) "move" else "copy"}"
                                    else if (activePane == Pane.SOURCE) "USB / SD \u2192 Phone" else "Phone \u2192 USB / SD",
                                    style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                        Row(Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp).padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ConsolePaneCard(
                                title = "USB / SD",
                                subtitle = (source.stack.joinToString("  \u203a  ") { it.name ?: "Folder" }.ifBlank { if (externalVolumes.isEmpty()) "No USB/SD drive connected" else externalVolumes.first().description }) + "  \u2022  ${visibleCount(source)} of ${source.items.size} items",
                                icon = Icons.Default.Usb,
                                active = activePane == Pane.SOURCE,
                                onActivate = { activePane = Pane.SOURCE },
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                onEject = externalVolumes.firstOrNull()?.let { volume -> { ejectVolume = volume } }
                            ) {
                                PaneBrowser("USB / SD", source, Pane.SOURCE, activePane == Pane.SOURCE, viewStyle, search, sortBy, sortAscending, showThumbnails, showHiddenSystemFiles, categoryFilter, favoritesOnly, favoriteUris,
                                    onActivate = { activePane = Pane.SOURCE }, onOpen = { navigatePage(Pane.SOURCE, it, source.root ?: it, source.stack + it) },
                                    onUp = { if (source.stack.size > 1) scan(Pane.SOURCE, source.stack[source.stack.lastIndex - 1], source.root!!, source.stack.dropLast(1)) },
                                    onCopy = { clipboard = it; clipboardRootUri = source.root?.uri; cutMode = false; message = "${it.size} item(s) copied" },
                                    onCut = { clipboard = it; clipboardRootUri = source.root?.uri; cutMode = true; message = "Cut selection staged for verified move." },
                                    onPreview = { preview = it }, onPreviewQueue = { previewQueue = it }, onManage = { activePane = Pane.SOURCE; managePane = Pane.SOURCE; manageItem = it; renameText = it.name; renameError = null },
                                    onDeleteSelection = { requestDelete(it, Pane.SOURCE) },
                                    onRefresh = { source.stack.lastOrNull()?.let { scan(Pane.SOURCE, it, source.root ?: it, source.stack) } },
                                    onMessage = { message = it },
                                    pageIdentity = "landscape-source", foldersFirst = foldersFirst, pinnedUris = pinnedFolders.map { it.uri }.toSet(), onTogglePin = { togglePinFolder(it) }, showEmptyState = source.root != null)
                            }
                            ConsolePaneCard(
                                title = "PHONE STORAGE \u2022 ဖုန်း",
                                subtitle = (phone.stack.joinToString("  \u203a  ") { it.name ?: "Folder" }.ifBlank { "Phone storage" }) + "  \u2022  ${visibleCount(phone)} of ${phone.items.size} items",
                                icon = Icons.Default.Smartphone,
                                active = activePane == Pane.PHONE,
                                onActivate = { activePane = Pane.PHONE },
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            ) {
                                PaneBrowser("PHONE STORAGE", phone, Pane.PHONE, activePane == Pane.PHONE, viewStyle, search, sortBy, sortAscending, showThumbnails, showHiddenSystemFiles, categoryFilter, favoritesOnly, favoriteUris,
                                    onActivate = { activePane = Pane.PHONE }, onOpen = { navigatePage(Pane.PHONE, it, phone.root ?: it, phone.stack + it) },
                                    onUp = { if (phone.stack.size > 1) scan(Pane.PHONE, phone.stack[phone.stack.lastIndex - 1], phone.root!!, phone.stack.dropLast(1)) },
                                    onCopy = { clipboard = it; clipboardRootUri = phone.root?.uri; cutMode = false }, onCut = { clipboard = it; clipboardRootUri = phone.root?.uri; cutMode = true },
                                    onPreview = { preview = it }, onPreviewQueue = { previewQueue = it }, onManage = { activePane = Pane.PHONE; managePane = Pane.PHONE; manageItem = it; renameText = it.name; renameError = null }, onDeleteSelection = { requestDelete(it, Pane.PHONE) },
                                    onRefresh = { phone.stack.lastOrNull()?.let { scan(Pane.PHONE, it, phone.root ?: it, phone.stack) } },
                                    onMessage = { message = it },
                                    pageIdentity = "landscape-phone", foldersFirst = foldersFirst, pinnedUris = pinnedFolders.map { it.uri }.toSet(), onTogglePin = { togglePinFolder(it) }, showEmptyState = phone.root != null)
                            }
                        }
                    } else {
                        val pane = if (activePane == Pane.SOURCE) source else phone
                        ConsolePaneCard(
                            title = if (activePane == Pane.SOURCE) "USB / SD" else "PHONE STORAGE \u2022 ဖုန်း",
                            // Portrait: the breadcrumb in the top bar is the single
                            // location indicator, so this header shows count only.
                            subtitle = when {
                                pane.loading -> "Loading\u2026"
                                pane.stack.isEmpty() -> if (activePane == Pane.SOURCE) (if (externalVolumes.isEmpty()) "No USB/SD drive connected" else externalVolumes.first().description) else "No folder open yet"
                                else -> { val shown = visibleCount(pane); if (shown != pane.items.size) "$shown of ${pane.items.size} items" else "${pane.items.size} items" }
                            },
                            icon = if (activePane == Pane.SOURCE) Icons.Default.Usb else Icons.Default.Smartphone,
                            active = true,
                            onActivate = {},
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                            onEject = if (activePane == Pane.SOURCE) {
                                externalVolumes.firstOrNull()?.let { volume -> { ejectVolume = volume } }
                            } else null
                        ) {
                            PaneBrowser(if (activePane == Pane.SOURCE) "USB / SD" else "PHONE STORAGE", pane, activePane, true, viewStyle, search, sortBy, sortAscending, showThumbnails, showHiddenSystemFiles, categoryFilter, favoritesOnly, favoriteUris,
                                onActivate = {}, onOpen = { doc -> val p = if (activePane == Pane.SOURCE) source else phone; navigatePage(activePane, doc, p.root ?: doc, p.stack + doc) },
                                onUp = { val p = if (activePane == Pane.SOURCE) source else phone; if (p.stack.size > 1) scan(activePane, p.stack[p.stack.lastIndex - 1], p.root!!, p.stack.dropLast(1)) },
                                onCopy = { clipboard = it; clipboardRootUri = pane.root?.uri; cutMode = false; message = "${it.size} item(s) copied" },
                                onCut = { clipboard = it; clipboardRootUri = pane.root?.uri; cutMode = true; message = "Cut selection staged for verified move." },
                                onPreview = { preview = it }, onPreviewQueue = { previewQueue = it }, onManage = { managePane = activePane; manageItem = it; renameText = it.name; renameError = null }, onDeleteSelection = { requestDelete(it, activePane) }, onRefresh = { val current = if (activePane == Pane.SOURCE) source else phone; current.stack.lastOrNull()?.let { scan(activePane, it, current.root ?: it, current.stack) } }, onMessage = { message = it }, pageIdentity = activeLayerLabel, foldersFirst = foldersFirst, pinnedUris = pinnedFolders.map { it.uri }.toSet(), onTogglePin = { togglePinFolder(it) }, showEmptyState = pane.root != null)
                        }
                    }
                    if (message.startsWith("Cannot") || message.contains("failed", true) || message.contains("denied", true)) Text(message, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp))
                }
            }
        }
      }

    // Safe Eject dialog: never eject mid-write silently. Active jobs on
    // the volume must finish or be cancelled first; when idle, app-side
    // preparation runs and system Storage settings does the real unmount.
    ejectVolume?.let { volume ->
        val activeOps = activeOpsOnVolume(volume)
        val editorOpenOnVolume = preview?.doc?.uri?.let {
            ExternalVolumes.isUriOnVolume(it, volume)
        } == true
            AlertDialog(
                onDismissRequest = { ejectVolume = null },
                icon = { Icon(Icons.Default.Eject, contentDescription = null) },
                title = { Text("Safe Eject / လုံခြုံစွာ ထုတ်ရန်") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(volume.description, fontWeight = FontWeight.Bold)
                        when {
                            activeOps.isNotEmpty() -> Text(
                                "${activeOps.size} copy job(s) are still using this drive. Ejecting now could corrupt the file being written. " +
                                    "Wait for them to finish, or cancel the queue first. • " +
                                    "Copy ${activeOps.size} ခု လုပ်နေဆဲပါ။ အခု ဖြုတ်ရင် ရေးလက်စ file ပျက်နိုင်ပါတယ်။ " +
                                    "ပြီးအောင် စောင့်ပါ၊ ဒါမှမဟုတ် queue ကို အရင် ရပ်ပါ။"
                            )
                            editorOpenOnVolume -> Text(
                                "A file from this drive is open in the viewer/editor. Save and close it first, then eject. • " +
                                    "ဒီ drive က file တစ်ခု ဖွင့်ထားဆဲပါ။ သိမ်းပြီး ပိတ်ပြီးမှ ထုတ်ပါ။"
                            )
                            else -> Text(
                                "No copy is running on this drive. The app will close everything it holds on the drive, " +
                                    "then open Android Storage settings: tap the drive, tap Eject, wait for it to disappear, then unplug. " +
                                    "Android does not let normal apps unmount USB by themselves, so that last tap is in Settings. • " +
                                    "Copy လုပ်နေတာ မရှိပါ။ App က drive ပေါ်က ဖွင့်ထားတာတွေ ပိတ်ပေးပြီး Storage settings ဖွင့်ပေးပါမယ် — " +
                                    "drive ကို နှိပ်၊ Eject နှိပ်၊ ပျောက်သွားမှ stick ကို ဖြုတ်ပါ။"
                            )
                        }
                    }
                },
                confirmButton = {
                    when {
                        activeOps.isNotEmpty() -> TextButton(onClick = {
                            activeOps.forEach { TransferQueue.cancel(context, it) }
                            CopyReports.cancelPausedNotification(context)
                            CopyReports.maybeFinalize(context)
                            history = TransferQueue.all(context)
                            copyReports = CopyReports.all(context)
                            ejectVolume = null
                            message = "Copy jobs cancelled. Wait a moment for the current file to stop, then tap Safe Eject again. " +
                                "Incomplete copies are discarded; source files are untouched. • " +
                                "Copy တွေ ရပ်လိုက်ပါပြီ။ ခဏစောင့်ပြီး Safe Eject ပြန်နှိပ်ပါ။ မူရင်း file တွေ မထိပါ။"
                        }) { Text("Cancel queue / Queue ရပ်ရန်") }
                        editorOpenOnVolume -> TextButton(onClick = { ejectVolume = null }) {
                            Text("OK")
                        }
                        else -> TextButton(onClick = { prepareEject(volume) }) {
                            Text("Prepare & open Settings")
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { ejectVolume = null }) {
                        Text(if (activeOps.isNotEmpty()) "Wait / စောင့်မယ်" else "Cancel / မလုပ်တော့ပါ")
                    }
                }
            )
    }

    // Paste conflict prompt: nothing is queued until the user chooses.
    pasteConflictPane?.let { conflictPane ->
            AlertDialog(
                onDismissRequest = {
                    pasteConflictPane = null
                    pasteConflictNames = emptyList()
                    message = "Paste cancelled. Nothing was copied or overwritten. • မကူးတော့ပါ။ ဘာမှ မပျက်ပါ။"
                },
                title = { Text("Same-name files / နာမည်တူ file များ") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "${pasteConflictNames.size} file(s) already exist in the destination folder: " +
                                pasteConflictNames.take(5).joinToString(", ") +
                                if (pasteConflictNames.size > 5) " \u2026" else ""
                        )
                        Text(
                            "Skip keeps the existing files. Keep both saves copies with (1), (2) names. " +
                                "Replace overwrites only after the new copy is verified, keeping the old file until then. • " +
                                "Skip = ရှိပြီးသား မထိ။ Keep both = နာမည်ခွဲသိမ်း။ Replace = အသစ် စစ်ပြီးမှ အဟောင်းကို လဲ။",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    Column {
                        TextButton(onClick = {
                            pasteConflictPane = null; pasteConflictNames = emptyList()
                            pasteTo(conflictPane, "skip")
                        }) { Text("Skip existing / ရှိပြီးသား ကျော်ရန်") }
                        TextButton(onClick = {
                            pasteConflictPane = null; pasteConflictNames = emptyList()
                            pasteTo(conflictPane, "keepBoth")
                        }) { Text("Keep both / နှစ်ခုလုံး ထားရန်") }
                        TextButton(onClick = {
                            pasteConflictPane = null; pasteConflictNames = emptyList()
                            pasteTo(conflictPane, "replace")
                        }) { Text("Replace / အစားထိုးရန်") }
                    }
                },
                dismissButton = {
                    TextButton(onClick = {
                        pasteConflictPane = null
                        pasteConflictNames = emptyList()
                        message = "Paste cancelled. Nothing was copied or overwritten. • မကူးတော့ပါ။ ဘာမှ မပျက်ပါ။"
                    }) { Text("Cancel / မလုပ်တော့ပါ") }
                }
            )
    }

    preview?.let { item ->
        val editableText = remember(item.doc.uri, item.name) {
            !item.isDirectory && (isEditableTextFile(item.name, item.mimeType) ||
                (item.mimeType == null && isEditableTextFile(
                    item.name, runCatching { item.doc.type }.getOrNull()
                )))
        }
        if (editableText) {
                TextEditorScreen(
                    uri = item.doc.uri,
                    displayName = item.name,
                    onClose = { preview = null; mediaLibraryRefreshSignal++ },
                    fileSize = item.size,
                    mimeType = item.mimeType
                )
        } else {
            MediaCenter(uri = item.doc.uri, fileName = item.name, fileSize = item.size, onClose = { preview = null; mediaLibraryRefreshSignal++ }, queue = previewQueue)
        }
    }

    if (newTextFileDialog) {
            CreateTextFileDialog(
                onDismiss = { newTextFileDialog = false },
                onCreate = { name ->
                    newTextFileDialog = false
                    createTextFileInCurrentFolder(name)
                }
            )
    }

    manageItem?.let { item ->
        AlertDialog(
            onDismissRequest = { manageItem = null; renameError = null },
            title = { Text(if (item.isDirectory) "Folder Properties" else "File Properties", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold) },
            text = {
                val mime = item.mimeType ?: item.doc.type ?: if (item.isDirectory) "Folder" else "Unknown file"
                val parentPath = (if (managePane == Pane.SOURCE) source else phone).stack.joinToString(" / ") { it.name ?: "Storage" }
                val modifiedText = if (item.modified > 0L) java.text.SimpleDateFormat("dd MMM yyyy • HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.modified)) else "Unavailable"
                Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = MaterialTheme.shapes.extraLarge, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!item.isDirectory && (mime.startsWith("image/") || mime.startsWith("video/"))) {
                                MediaFileThumbnail(item.doc.uri, Modifier.fillMaxWidth().height(132.dp), mime)
                            } else {
                                if (item.isDirectory) {
                                    BrowserFolderGlyph(
                                        item,
                                        pinned = item.doc.uri.toString() in pinnedFolders.map { it.uri }.toSet(),
                                        iconSize = 84.dp
                                    )
                                } else {
                                    ProFileIcon(fileName = item.name, mimeType = item.mimeType ?: item.doc.type, size = 80.dp)
                                }
                            }
                            Text(item.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(if (item.isDirectory) "FOLDER" else mime.uppercase(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(if (item.doc.uri.toString() in favoriteUris) "★ Saved in Favorites" else "☆ Not in Favorites",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    Text("FILE INFORMATION", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    @Composable fun InfoLine(label: String, value: String, icon: ImageVector) {
                        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
                            Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(value, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                    InfoLine("Size", if (item.isDirectory) "Folder • size not calculated" else "${formatBytes(item.size)} (${item.size} bytes)", Icons.Default.Storage)
                    InfoLine("Location", parentPath.ifBlank { "Storage root" }, Icons.Default.FolderOpen)
                    InfoLine("Modified", modifiedText, Icons.Default.Schedule)
                    InfoLine("MIME type", mime, Icons.Default.Description)
                    InfoLine("URI", item.doc.uri.toString(), Icons.Default.Link)
                    HorizontalDivider()
                    Text("Rename \u2022 အမည်ပြောင်းရန်", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                    OutlinedTextField(
                        value = renameText,
                        onValueChange = { renameText = it; renameError = null },
                        singleLine = true,
                        isError = renameError != null,
                        supportingText = { renameError?.let { Text(it) } },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("New name \u2022 အမည်အသစ်") }
                    )
                }
            },
            confirmButton = {
                Row {
                    if (item.isDirectory) {
                        TextButton(onClick = {
                            togglePinFolder(item)
                            manageItem = null
                        }) { Text(if (item.doc.uri.toString() in pinnedFolders.map { it.uri }.toSet()) "Unpin" else "Pin to top") }
                    }
                    TextButton(onClick = {
                        val key = item.doc.uri.toString()
                        val updated = if (key in favoriteUris) favoriteUris - key else favoriteUris + key
                        favoriteUris = updated
                        context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putStringSet("favorite_uris", updated).apply()
                        message = if (key in updated) "Added to Favorites." else "Removed from Favorites."
                        manageItem = null
                    }) { Text(if (item.doc.uri.toString() in favoriteUris) "Unfavorite" else "Favorite") }
                    TextButton(onClick = {
                    val nextName = renameText.trim()
                    if (isProtectedInternalUri(item.doc.uri)) {
                        renameError = "Android/data and Android/obb are restricted."
                    } else {
                        scope.launch {
                            val validation = withContext(Dispatchers.IO) {
                                val parent = if (managePane == Pane.SOURCE) source.stack.lastOrNull() else phone.stack.lastOrNull()
                                val siblingNames = runCatching { parent?.listFiles()?.filter { it.uri != item.doc.uri }?.mapNotNull { it.name }.orEmpty() }.getOrDefault(emptyList())
                                InternalStoragePolicy.validateRenameName(nextName, item.name, siblingNames)
                            }
                            if (validation != null) {
                                renameError = validation
                                return@launch
                            }
                            val ok = withContext(Dispatchers.IO) { runCatching { item.doc.renameTo(nextName) }.getOrDefault(false) }
                            if (ok) {
                                message = "Renamed to $nextName"
                                val paneState = if (managePane == Pane.SOURCE) source else phone
                                paneState.stack.lastOrNull()?.let { scan(managePane, it, paneState.root ?: it, paneState.stack) }
                                manageItem = null
                                renameError = null
                            } else {
                                renameError = "Rename failed; storage provider refused the operation."
                            }
                        }
                    }
                }) { Text("Rename") }
                }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { clipboard = listOf(item.doc.uri); clipboardRootUri = if (managePane == Pane.SOURCE) source.root?.uri else phone.root?.uri; cutMode = false; message = "Folder/file copied to clipboard"; manageItem = null }) { Text("Copy") }
                    TextButton(onClick = { clipboard = listOf(item.doc.uri); clipboardRootUri = if (managePane == Pane.SOURCE) source.root?.uri else phone.root?.uri; cutMode = true; message = "Folder/file staged for move"; manageItem = null }) { Text("Cut") }
                    TextButton(onClick = {
                        if (isProtectedInternalUri(item.doc.uri)) {
                            message = "Android/data and Android/obb are restricted."
                            manageItem = null
                        } else {
                            if (confirmBeforeDelete) deleteConfirmItems = listOf(item) else requestDelete(listOf(item), managePane)
                            manageItem = null
                        }
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { manageItem = null }) { Text("Cancel") }
                }
            }
        )
    }

    if (deleteConfirmItems.isNotEmpty()) {
        val targets = deleteConfirmItems
        val protectedCount = targets.count { isProtectedInternalUri(it.doc.uri) }
        val recyclableCount = targets.count {
            !isProtectedInternalUri(it.doc.uri) && RecycleBin.isRecyclable(it.doc.uri)
        }
        val permanentCount = targets.size - protectedCount - recyclableCount
        AlertDialog(
            onDismissRequest = { deleteConfirmItems = emptyList() },
            title = {
                Text(
                    when {
                        permanentCount == 0 && targets.size == 1 -> "Move to Recycle Bin?"
                        permanentCount == 0 -> "Move ${targets.size} items to Recycle Bin?"
                        recyclableCount == 0 && targets.size == 1 -> "Delete item permanently?"
                        recyclableCount == 0 -> "Delete ${targets.size} items permanently?"
                        else -> "Delete ${targets.size} items?"
                    }
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = if (permanentCount > 0) MaterialTheme.colorScheme.errorContainer
                            else MaterialTheme.colorScheme.primaryContainer,
                        shape = MaterialTheme.shapes.large
                    ) {
                        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                if (permanentCount > 0) Icons.Default.DeleteForever else Icons.Default.Delete,
                                null,
                                tint = if (permanentCount > 0) MaterialTheme.colorScheme.error
                                    else MaterialTheme.colorScheme.primary
                            )
                            Spacer(Modifier.width(10.dp))
                            Text("${targets.size} selected \u2022 ${targets.count { it.isDirectory }} folders \u2022 ${targets.count { !it.isDirectory }} files",
                                style = MaterialTheme.typography.titleSmall)
                        }
                    }
                    Text(targets.take(5).joinToString("\n") { (if (it.isDirectory) "Folder: " else "File: ") + it.name } +
                        if (targets.size > 5) "\n\u2026 and ${targets.size - 5} more" else "",
                        style = MaterialTheme.typography.bodySmall)
                    if (recyclableCount > 0) {
                        Text(
                            "$recyclableCount phone item(s) will move to the Recycle Bin \u2014 you can restore them later. " +
                                "Recycle Bin သို့ ရွှေ့မည်။ Restore ပြန်လုပ်လို့ရသည်။",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    if (permanentCount > 0) {
                        Text(
                            "$permanentCount USB/SD item(s) will be PERMANENTLY deleted and cannot be restored. " +
                                "Stick/SD က item တွေကတော့ အပြီးဖျက်မည်၊ ပြန်ယူ၍ မရပါ။",
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (protectedCount > 0) Text("$protectedCount protected item(s) will be skipped.",
                        color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleteConfirmItems = emptyList()
                    performDelete(targets, managePane)
                }) {
                    Text(
                        when {
                            permanentCount == 0 -> "Move to Recycle Bin"
                            recyclableCount == 0 -> "Delete permanently"
                            else -> "Delete"
                        },
                        color = if (permanentCount > 0) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.primary
                    )
                }
            },
            dismissButton = { TextButton(onClick = { deleteConfirmItems = emptyList() }) { Text("Cancel") } }
        )
    }


    if (newFolderDialog) {
        AlertDialog(
            onDismissRequest = { newFolderDialog = false; newFolderError = null },
            title = { Text("Create new folder \u2022 Folder အသစ်") },
            text = {
                OutlinedTextField(
                    value = newFolderName,
                    onValueChange = { newFolderName = it; newFolderError = null },
                    label = { Text("Folder name \u2022 အမည်") },
                    singleLine = true,
                    isError = newFolderError != null,
                    supportingText = { newFolderError?.let { Text(it) } },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val name = newFolderName.trim()
                    val invalid = name.isBlank() || name == "." || name == ".." ||
                        name.contains("/") || name.contains(92.toChar()) || name.any { it.code < 32 }
                    if (invalid) {
                        newFolderError = "Enter a valid folder name. \u2022 မှန်ကန်သော အမည် ထည့်ပါ။"
                    } else {
                        val current = (if (activePane == Pane.PHONE) phone else source).stack.lastOrNull()
                        if (current == null || !current.isDirectory) {
                            newFolderError = "Open a destination folder first. \u2022 Folder အရင် ဖွင့်ပါ။"
                        } else {
                            newFolderDialog = false
                            scope.launch {
                                val outcome = withContext(Dispatchers.IO) {
                                    runCatching {
                                        if (current.findFile(name) != null) throw IllegalStateException("A file or folder with this name already exists.")
                                        val created = if (current.uri.scheme == "file") {
                                            val target = File(current.uri.path ?: error("Invalid folder path"), name)
                                            if (!target.mkdir()) throw IllegalStateException("Could not create folder.")
                                            true
                                        } else current.createDirectory(name) != null
                                        if (!created) throw IllegalStateException("Storage provider refused to create the folder.")
                                    }
                                }
                                message = outcome.fold({ "Folder created: $name" }, { "Create folder failed: ${it.message}" })
                                val state = if (activePane == Pane.PHONE) phone else source
                                state.stack.lastOrNull()?.let { scan(activePane, it, state.root ?: it, state.stack) }
                            }
                        }
                    }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { newFolderDialog = false; newFolderError = null }) { Text("Cancel \u2022 မလုပ်တော့ပါ") } }
        )
    }

    if (globalSearchOpen) GlobalSearchDialog(onDismiss = { globalSearchOpen = false }, onOpenFile = { item -> globalSearchOpen = false; previewQueue = emptyList(); preview = item })

    reportDialog?.let { report ->
        val elapsedSeconds = report.elapsedMs / 1000L
        val elapsedText = when {
            elapsedSeconds < 60L -> "${elapsedSeconds}s"
            elapsedSeconds < 3600L -> "${elapsedSeconds / 60L}m ${elapsedSeconds % 60L}s"
            else -> "${elapsedSeconds / 3600L}h ${(elapsedSeconds % 3600L) / 60L}m"
        }
        AlertDialog(
            onDismissRequest = { reportDialog = null },
            title = { Text("Copy report \u2022 \u1021\u1005\u102e\u101b\u1004\u103a\u1001\u1036\u1005\u102c") },
            text = {
                Column(
                    Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text("Destination: ${report.destinationLabel}", fontWeight = FontWeight.SemiBold)
                    Text("\u1021\u1031\u102c\u1004\u103a Succeeded: ${report.succeeded} / ${report.total}")
                    if (report.failed > 0) Text("\u1000\u103b\u1014\u103a Failed: ${report.failed}", color = MaterialTheme.colorScheme.error)
                    if (report.skipped > 0) Text("\u1000\u103b\u1031\u102c\u103a Skipped (already existed): ${report.skipped}")
                    if (report.cancelled > 0) Text("\u101b\u1015\u103a Cancelled: ${report.cancelled}")
                    Text("Copied: ${formatBytes(report.copiedBytes)} of ${formatBytes(report.totalBytes)} \u2022 Time: $elapsedText")
                    Text(
                        "Finished: " + java.text.SimpleDateFormat("dd MMM yyyy, HH:mm", java.util.Locale.US)
                            .format(java.util.Date(report.finishedAt)),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (report.failures.isNotEmpty()) {
                        HorizontalDivider()
                        Text("\u1000\u103b\u1014\u103a\u1010\u102c\u1010\u103d\u1031 \u2022 Failed / cancelled files", fontWeight = FontWeight.SemiBold)
                        report.failures.forEach { failure ->
                            Column {
                                Text(failure.fileName, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    failure.reason,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                    }
                    if (report.skippedNames.isNotEmpty()) {
                        HorizontalDivider()
                        Text("\u1000\u103b\u1031\u102c\u103a\u1010\u102c\u1010\u103d\u1031 \u2022 Skipped (not overwritten)", fontWeight = FontWeight.SemiBold)
                        report.skippedNames.forEach { name ->
                            Text(name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            },
            confirmButton = {
                Row {
                    if (report.failures.isNotEmpty()) {
                        TextButton(onClick = {
                            val queued = TransferQueue.retryFailed(
                                context,
                                report.failures.map { it.jobId },
                                report.destinationLabel
                            )
                            message = if (queued > 0) {
                                "Retrying $queued failed file(s) only"
                            } else {
                                "Nothing to retry \u2014 those files may already have been retried."
                            }
                            history = TransferQueue.all(context)
                            reportDialog = null
                        }) { Text("Retry failed only") }
                    }
                    TextButton(onClick = { reportDialog = null }) { Text("Close") }
                }
            }
        )
    }

    if (showNotificationRationale) {
        AlertDialog(
            onDismissRequest = {
                showNotificationRationale = false
                notificationRationaleDeclined = true
                context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("notification_rationale_declined", true).apply()
            },
            title = { Text("Notifications \u2022 \u1021\u101e\u102d\u1015\u1031\u1038\u1001\u103bက်") },
            text = {
                Text(
                    "Copy လုပ်နေတုန်း screen ပိတ်ထားလည်း progress နှင့် ပြီးစီးမှု အစီရင်ခံစာကို သိရှိရန် notification ဖွင့်ပေးပါ။ " +
                        "Pause/Resume \u101cည်း notification \u1000နေ \u101cုပ်လို့ရသည်။\n\n" +
                        "Allow notifications so copy progress, Pause/Resume and the completion report reach you with the screen off. " +
                        "Copying still works without them."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showNotificationRationale = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notificationPermissionLauncher.launch(
                            android.Manifest.permission.POST_NOTIFICATIONS
                        )
                    }
                }) { Text("Allow \u2022 ခွင့်ပြုမည်") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showNotificationRationale = false
                    notificationRationaleDeclined = true
                    context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
                        .edit().putBoolean("notification_rationale_declined", true).apply()
                }) {
                    Text("Not now \u2022 \u1019လုပ်သေးဘူး")
                }
            }
        )
    }

    details?.let { job ->
        AlertDialog(onDismissRequest = { details = null }, title = { Text("Transfer details") }, text = {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text("File: ${job.fileName}"); Text("Status: ${job.state}"); Text("Progress: ${job.progress}%")
                Text("Size: ${formatBytes(job.size)}"); Text("Attempts: ${job.attempt}"); Text(job.message)
            }
        }, confirmButton = { TextButton(onClick = { details = null }) { Text("Close") } })
    }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaneBrowser(
    title: String, pane: PaneState, which: Pane, active: Boolean, viewStyle: String, search: String,
    sortBy: String, sortAscending: Boolean, showThumbnails: Boolean, showHiddenSystemFiles: Boolean, categoryFilter: String,
    favoritesOnly: Boolean, favoriteUris: Set<String>,
    onActivate: () -> Unit, onOpen: (DocumentFile) -> Unit, onUp: () -> Unit,
    onCopy: (List<Uri>) -> Unit, onCut: (List<Uri>) -> Unit, onPreview: (BrowserItem) -> Unit,
    onManage: (BrowserItem) -> Unit = {}, onDeleteSelection: (List<BrowserItem>) -> Unit = {}, onRefresh: () -> Unit = {}, onMessage: (String) -> Unit = {}, pageIdentity: String = "",
    foldersFirst: Boolean = true, pinnedUris: Set<String> = emptySet(), onTogglePin: (BrowserItem) -> Unit = {},
    onPreviewQueue: (List<Pair<Uri, String>>) -> Unit = {}, modifier: Modifier = Modifier,
    showEmptyState: Boolean = true
) {
    val context = LocalContext.current
    var selected by remember(which, pageIdentity, pane.stack.lastOrNull()?.uri?.toString()) { mutableStateOf(setOf<String>()) }
    var anchorIndex by remember(which, pageIdentity, pane.stack.lastOrNull()?.uri?.toString()) { mutableIntStateOf(-1) }
    var selectedMoreExpanded by remember { mutableStateOf(false) }
    var batchRenameOpen by remember { mutableStateOf(false) }
    BackHandler(enabled = active && selected.isNotEmpty()) { selected = emptySet(); anchorIndex = -1 }
    val visible = remember(pane.items, search, categoryFilter, sortBy, sortAscending, foldersFirst, pinnedUris, favoritesOnly, favoriteUris, showHiddenSystemFiles) {
        val filtered = pane.items.filter { item ->
            val mime = (item.mimeType ?: item.doc.type).orEmpty().lowercase()
            val matchesCategory = when (categoryFilter) {
                "Video" -> mime.startsWith("video/")
                "Images" -> mime.startsWith("image/")
                "Documents" -> mime.startsWith("text/") || mime == "application/pdf" || mime.contains("document") || mime.contains("word") || mime.contains("spreadsheet") || mime.contains("presentation")
                "Downloads" -> true
                else -> true
            }
            val lowerName = item.name.lowercase()
            val systemMetadata = lowerName in setOf("thumbs.db", "desktop.ini", ".ds_store", "ehthumbs.db", "system volume information", "\$recycle.bin")
            val hiddenOrSystem = item.name.startsWith(".") || systemMetadata
            matchesCategory && (showHiddenSystemFiles || !hiddenOrSystem) && item.name.contains(search, true) && (!favoritesOnly || item.doc.uri.toString() in favoriteUris)
        }
        val nameComparator = Comparator<BrowserItem> { a, b -> naturalNameCompare(a.name, b.name) }
        val primaryComparator: Comparator<BrowserItem> = when (sortBy) {
            "Type" -> compareBy<BrowserItem> { (it.mimeType ?: it.doc.type) ?: "application/octet-stream" }
            "Size" -> compareBy<BrowserItem> { it.size }
            "Modified" -> compareBy<BrowserItem> { it.modified }
            else -> nameComparator
        }
        // Direction applies to the primary key only; the natural-name
        // tie-break always stays ascending so descending lists stay readable.
        val directed = Comparator<BrowserItem> { a, b ->
            val primary = primaryComparator.compare(a, b)
            val directedPrimary = if (sortAscending) primary else -primary
            if (directedPrimary != 0) directedPrimary else nameComparator.compare(a, b)
        }
        // Pinned folders always come first in the browsing list itself, then
        // (optionally) the remaining folders, then the chosen sort order.
        // Descending reverses only the sort comparator, never the pinned /
        // folders-first grouping, so a pinned folder can never sink.
        filtered.sortedWith(Comparator { a, b ->
            val aPinned = if (a.isDirectory && a.doc.uri.toString() in pinnedUris) 0 else 1
            val bPinned = if (b.isDirectory && b.doc.uri.toString() in pinnedUris) 0 else 1
            if (aPinned != bPinned) return@Comparator aPinned - bPinned
            if (foldersFirst && a.isDirectory != b.isDirectory) {
                return@Comparator if (a.isDirectory) -1 else 1
            }
            directed.compare(a, b)
        })
    }
    val selectedItems = visible.filter { it.doc.uri.toString() in selected }
    fun previewQueueFor(item: BrowserItem): List<Pair<Uri, String>> {
        val group = when (item.name.substringAfterLast('.', "").lowercase()) {
            in setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "svg", "tif", "tiff") ->
                setOf("jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "avif", "svg", "tif", "tiff")
            in setOf("mp4", "m4v", "mov", "3gp", "webm", "mkv", "mpeg", "mpg", "avi", "flv", "wmv") ->
                setOf("mp4", "m4v", "mov", "3gp", "webm", "mkv", "mpeg", "mpg", "avi", "flv", "wmv")
            in setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "mid", "midi", "wma") ->
                setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac", "amr", "mid", "midi", "wma")
            else -> return emptyList()
        }
        return visible.filter {
            !it.isDirectory && it.name.substringAfterLast('.', "").lowercase() in group
        }.map { it.doc.uri to it.name }
    }
    fun openPreview(item: BrowserItem) {
        onPreviewQueue(previewQueueFor(item))
        onPreview(item)
    }
    val zipScope = rememberCoroutineScope()
    var zipCreateOpen by remember { mutableStateOf(false) }
    var zipArchiveName by remember { mutableStateOf("Archive.zip") }
    var zipItems by remember { mutableStateOf<List<BrowserItem>>(emptyList()) }
    var zipDestination by remember { mutableStateOf<DocumentFile?>(null) }
    var zipDestinationRoot by remember { mutableStateOf<DocumentFile?>(null) }
    var zipDestinationStack by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var zipDestinationFolders by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var zipCreating by remember { mutableStateOf(false) }
    LaunchedEffect(zipDestination?.uri) {
        val folder = zipDestination
        zipDestinationFolders = if (folder == null) emptyList() else withContext(Dispatchers.IO) {
            runCatching { folder.listFiles().filter { it.isDirectory }.sortedBy { it.name?.lowercase().orEmpty() } }.getOrDefault(emptyList())
        }
    }
    if (zipCreateOpen) {
        val targetFolder = zipDestination
        val zipBlockedFolder = zipItems.firstOrNull { item ->
            item.isDirectory && targetFolder != null &&
                (uriIsSameOrDescendant(targetFolder.uri, item.doc.uri) ||
                    zipDestinationStack.any { segment -> segment.uri == item.doc.uri })
        }
        AlertDialog(
            onDismissRequest = { if (!zipCreating) zipCreateOpen = false },
            title = { Text("Create ZIP inside Pro File Manager") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = zipArchiveName,
                        onValueChange = { zipArchiveName = it },
                        label = { Text("Archive name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !zipCreating
                    )
                    Text("Save location", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    Text(zipDestinationStack.joinToString("  ›  ") { it.name ?: "Storage" }.ifBlank { targetFolder?.name ?: "Storage" },
                        style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(
                            enabled = !zipCreating && zipDestinationStack.size > 1,
                            onClick = {
                                zipDestinationStack = zipDestinationStack.dropLast(1)
                                zipDestination = zipDestinationStack.lastOrNull() ?: zipDestinationRoot
                            }
                        ) { Icon(Icons.Default.ArrowUpward, null); Spacer(Modifier.width(4.dp)); Text("Up") }
                        Spacer(Modifier.weight(1f))
                        Text("${zipDestinationFolders.size} folders", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (zipDestinationFolders.isEmpty()) {
                        Text("No subfolders in this location.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 190.dp)) {
                            items(zipDestinationFolders, key = { it.uri.toString() }) { folder ->
                                Row(
                                    Modifier.fillMaxWidth().clickable(enabled = !zipCreating) {
                                        zipDestinationStack = zipDestinationStack + folder
                                        zipDestination = folder
                                    }.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    ProFolderIcon(size = 36.dp, variant = if (folder.uri.toString() in pinnedUris) ProFolderVariant.Pinned else ProFolderVariant.Normal)
                                    Spacer(Modifier.width(10.dp))
                                    Text(folder.name ?: "Folder", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    Text("Selected: ${zipItems.size} item(s)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (zipBlockedFolder != null) {
                        Text(
                            "Cannot create the ZIP inside \u201c${zipBlockedFolder.name}\u201d because that folder is being zipped. " +
                                "Tap Up and choose a folder outside it. \u2022 " +
                                "ZIP လုပ်မည့် folder အတွင်းမှာ ZIP ဖိုင် မဖန်တီးနိုင်ပါ။ Up နှိပ်ပြီး အပြင် folder ကို ရွေးပါ။",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = !zipCreating && targetFolder != null && zipBlockedFolder == null, onClick = {
                    val cleanName = zipArchiveName.trim().let { if (it.endsWith(".zip", true)) it else "$it.zip" }
                    // Reject a blank stem: ".zip" (or ".ZIP") is not a name.
                    val stem = cleanName.dropLast(4)
                    val valid = stem.isNotBlank() && stem != "." && stem != ".." &&
                        cleanName.length <= 255 &&
                        cleanName.none { it == '/' || it == '\\' || it.isISOControl() }
                    if (zipBlockedFolder != null) {
                        onMessage("Cannot create the ZIP inside the folder being zipped. Choose a folder outside it. \u2022 ZIP လုပ်မည့် folder အပြင်မှာ ရွေးပါ။")
                    } else if (!valid) {
                        onMessage("Enter a valid ZIP file name.")
                    } else if (targetFolder == null) {
                        onMessage("Choose a destination folder inside the app.")
                    } else {
                        zipCreating = true
                        zipScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    require(targetFolder.findFile(cleanName) == null) { "A file or folder with this name already exists." }
                                    val output = targetFolder.createFile("application/zip", cleanName)
                                        ?: error("Storage provider could not create the ZIP file.")
                                    try {
                                        val count = ZipArchiveOperations.create(context, zipItems, output.uri)
                                        count
                                    } catch (failure: Throwable) {
                                        runCatching { output.delete() }
                                        throw failure
                                    }
                                }
                            }
                            zipCreating = false
                            zipCreateOpen = false
                            onMessage(result.fold({ "ZIP created inside this app: $cleanName • $it files" }, { "ZIP creation failed: ${it.message ?: "Unknown error"}" }))
                            onRefresh()
                        }
                    }
                }) { Text(if (zipCreating) "Creating…" else "Create ZIP here") }
            },
            dismissButton = { TextButton(enabled = !zipCreating, onClick = { zipCreateOpen = false }) { Text("Cancel") } }
        )
    }
    val actionPolicy = selectionActionPolicy(selectedItems.size, selectedItems.count { !it.isDirectory })
    val itemBounds = remember(which, pageIdentity, pane.stack.lastOrNull()?.uri?.toString()) { mutableStateMapOf<String, Rect>() }
    LaunchedEffect(visible) {
        val visibleUris = visible.map { it.doc.uri.toString() }.toSet()
        if (selected.any { it !in visibleUris }) {
            selected = selected.intersect(visibleUris)
            if (selected.isEmpty()) anchorIndex = -1
        }
        // Drop bounds for items no longer shown so drag-select cannot
        // resurrect filtered-out or deleted items.
        itemBounds.keys.filter { it !in visibleUris }.forEach { itemBounds.remove(it) }
    }
    var gridBounds by remember(which, pane.stack.lastOrNull()?.uri?.toString()) { mutableStateOf(Rect.Zero) }
    fun selectAt(point: Offset) {
        onActivate()
        val absolute = point + gridBounds.topLeft
        itemBounds.entries.firstOrNull { it.value.contains(absolute) }?.key?.let { selected = selected + it }
    }
    fun selectInterval() {
        val indices = visible.indices.filter { visible[it].doc.uri.toString() in selected }
        if (indices.isNotEmpty()) {
            val range = (indices.minOrNull()!!..indices.maxOrNull()!!).map { visible[it].doc.uri.toString() }.toSet()
            selected = selected + range
        }
    }
    Column(modifier.fillMaxSize().animateContentSize(tween(220))) {
        if (pane.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (visible.isEmpty() && !showEmptyState) {
            // Grant / no-drive card above already explains this state.
            Box(Modifier.weight(1f).fillMaxWidth())
        } else if (visible.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Icon(
                        when {
                            pane.loading -> Icons.Default.HourglassEmpty
                            search.isNotBlank() -> Icons.Default.SearchOff
                            favoritesOnly -> Icons.Default.StarBorder
                            else -> Icons.Default.FolderOpen
                        },
                        null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(44.dp)
                    )
                    Text(
                        when {
                            pane.loading -> "Loading\u2026"
                            search.isNotBlank() -> "No items match \u201c$search\u201d"
                            favoritesOnly -> "No favorites in this folder"
                            else -> "This folder is empty"
                        },
                        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface
                    )
                    if (!pane.loading) Text(
                        when {
                            search.isNotBlank() -> "Try a different search, or clear it from the menu."
                            favoritesOnly -> "Turn off Favorites only from the menu to see everything."
                            else -> "Files you copy or create here will appear in this list."
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        } else if (viewStyle.endsWith("icons")) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(when (viewStyle) { "Large icons" -> 3; "Small icons" -> 6; else -> 4 }),
                modifier = Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { gridBounds = it.boundsInRoot() }.pointerInput(visible, gridBounds) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val longPress = awaitLongPressOrCancellation(down.id)
                        if (longPress != null) {
                            selectAt(longPress.position)
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                selectAt(change.position)
                                change.consume()
                            }
                        }
                    }
                },
                contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                gridItems(visible, key = { it.doc.uri.toString() }) { item ->
                    val index = visible.indexOf(item)
                    val checked = item.doc.uri.toString() in selected
                    val selectionColor by animateColorAsState(if (checked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, animationSpec = tween(180), label = "grid-selection")
                    Column(
                        Modifier.fillMaxWidth()
                            .onGloballyPositioned { itemBounds[item.doc.uri.toString()] = it.boundsInRoot() }
                            .background(selectionColor, MaterialTheme.shapes.medium).animateContentSize(tween(180))
                            .combinedClickable(
                                onClick = {
                                    onActivate()
                                    if (selected.isNotEmpty()) {
                                        selected = if (checked) selected - item.doc.uri.toString() else selected + item.doc.uri.toString()
                                        anchorIndex = index
                                    } else if (item.isDirectory) onOpen(item.doc) else openPreview(item)
                                },
                                onLongClick = {
                                    onActivate()
                                    selected = selected + item.doc.uri.toString()
                                    anchorIndex = index
                                }
                            )
                            .padding(horizontal = 2.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Box(Modifier.size(when (viewStyle) { "Large icons" -> 104.dp; "Small icons" -> 54.dp; else -> 80.dp }), contentAlignment = Alignment.Center) {
                            if (!item.isDirectory && showThumbnails && ((item.mimeType ?: item.doc.type)?.startsWith("video/") == true || (item.mimeType ?: item.doc.type)?.startsWith("image/") == true)) MediaFileThumbnail(item.doc.uri, Modifier.fillMaxSize(), (item.mimeType ?: item.doc.type).orEmpty())
                            else {
                                if (item.isDirectory) {
                                    BrowserFolderGlyph(
                                        item,
                                        pinned = item.doc.uri.toString() in pinnedUris,
                                        iconSize = when (viewStyle) { "Large icons" -> 88.dp; "Small icons" -> 48.dp; else -> 68.dp }
                                    )
                                } else {
                                    ProFileIcon(
                                        fileName = item.name,
                                        mimeType = item.mimeType ?: item.doc.type,
                                        size = when (viewStyle) { "Large icons" -> 84.dp; "Small icons" -> 46.dp; else -> 64.dp }
                                    )
                                }
                            }
                            if (item.isDirectory && item.doc.uri.toString() in pinnedUris) {
                                Icon(Icons.Default.PushPin, "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.TopEnd).size(20.dp))
                            }
                            if (checked) {
                                Icon(Icons.Default.CheckCircle, "Selected", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.align(Alignment.BottomEnd).size(22.dp))
                            }
                        }
                        Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurface,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        if (!item.isDirectory) Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        } else {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth()
                    .onGloballyPositioned { gridBounds = it.boundsInRoot() }
                    .pointerInput(visible, gridBounds) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        val longPress = awaitLongPressOrCancellation(down.id)
                        if (longPress != null) {
                            selectAt(longPress.position)
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                selectAt(change.position)
                                change.consume()
                            }
                        }
                    }
                },
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                items(visible, key = { it.doc.uri.toString() }) { item ->
                    val index = visible.indexOf(item)
                    val checked = item.doc.uri.toString() in selected
                    val selectionColor by animateColorAsState(if (checked) MaterialTheme.colorScheme.primaryContainer else Color.Transparent, animationSpec = tween(180), label = "list-selection")
                    Row(Modifier.fillMaxWidth()
                        .onGloballyPositioned { itemBounds[item.doc.uri.toString()] = it.boundsInRoot() }
                        .background(selectionColor).animateContentSize(tween(180))
                        .combinedClickable(
                            onClick = {
                                onActivate()
                                if (selected.isNotEmpty()) selected = if (checked) selected - item.doc.uri.toString() else selected + item.doc.uri.toString()
                                else if (item.isDirectory) onOpen(item.doc) else openPreview(item)
                                anchorIndex = index
                            },
                            onLongClick = { onActivate(); selected = selected + item.doc.uri.toString(); anchorIndex = index }
                        ).padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (!item.isDirectory && showThumbnails && ((item.mimeType ?: item.doc.type)?.startsWith("video/") == true || (item.mimeType ?: item.doc.type)?.startsWith("image/") == true)) MediaFileThumbnail(item.doc.uri, Modifier.size(52.dp), (item.mimeType ?: item.doc.type).orEmpty())
                        else {
                            if (item.isDirectory) {
                                BrowserFolderGlyph(item, compact = true, pinned = item.doc.uri.toString() in pinnedUris)
                            } else {
                                ProFileIcon(fileName = item.name, mimeType = item.mimeType ?: item.doc.type, size = 46.dp)
                            }
                        }
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                                if (item.isDirectory && item.doc.uri.toString() in pinnedUris) {
                                    Spacer(Modifier.width(6.dp))
                                    Icon(Icons.Default.PushPin, "Pinned", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
                                }
                            }
                            if (!item.isDirectory) Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (viewStyle == "Details") {
                                Text("Type: " + ((item.mimeType ?: item.doc.type) ?: "Folder") + "  •  Size: " + formatBytes(item.size), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                                Text("Modified: " + if (item.modified > 0L) java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(item.modified)) else "Unavailable", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        AnimatedVisibility(visible = checked, enter = scaleIn(animationSpec = tween(150)) + fadeIn(tween(150)), exit = scaleOut(animationSpec = tween(120)) + fadeOut(tween(120))) {
                            Icon(Icons.Default.CheckCircle, "Selected", tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f))
                }
            }
        }
        if (selected.isNotEmpty()) {
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.primary, shadowElevation = 5.dp) {
                Row(Modifier.fillMaxWidth().height(58.dp).padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${selectedItems.size} selected \u2022 ရွေးထားသည်", color = MaterialTheme.colorScheme.onPrimary, style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${formatBytes(selectedItems.filterNot { it.isDirectory }.sumOf { it.size })} \u2022 ${selectedItems.count { it.isDirectory }} folders",
                            color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f), style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    TextButton(onClick = { selected = visible.map { it.doc.uri.toString() }.toSet() }) {
                        Icon(Icons.Default.SelectAll, null, tint = MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(4.dp)); Text("All \u2022 အားလုံး", color = MaterialTheme.colorScheme.onPrimary)
                    }
                    TextButton(onClick = { selectInterval() }, enabled = selected.size > 1) {
                        Icon(Icons.Default.SwapHoriz, null, tint = MaterialTheme.colorScheme.onPrimary); Spacer(Modifier.width(4.dp)); Text("Range", color = MaterialTheme.colorScheme.onPrimary)
                    }
                    IconButton(onClick = { selected = emptySet(); anchorIndex = -1; selectedMoreExpanded = false }) {
                        Icon(Icons.Default.Close, "Cancel selection", tint = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }
            Surface(Modifier.fillMaxWidth(), color = MaterialTheme.colorScheme.surface, shadowElevation = 8.dp) {
                Row(Modifier.fillMaxWidth().height(68.dp).padding(horizontal = 5.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                    @Composable fun SelectionAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
                        Column(Modifier.weight(1f).fillMaxHeight().clickable(enabled = enabled, onClick = onClick).padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                            Icon(icon, null, tint = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f), modifier = Modifier.size(23.dp))
                            Spacer(Modifier.height(3.dp))
                            Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f))
                        }
                    }
                    SelectionAction(Icons.Default.ContentCopy, "Copy \u2022 ကူး", selectedItems.isNotEmpty()) { onCopy(selectedItems.map { it.doc.uri }) }
                    SelectionAction(Icons.Default.ContentCut, "Cut \u2022 ဖြတ်", selectedItems.isNotEmpty()) { onCut(selectedItems.map { it.doc.uri }) }
                    SelectionAction(Icons.Default.DeleteOutline, "Delete \u2022 ဖျက်", selectedItems.isNotEmpty()) {
                        // Keep selection until delete actually runs; cancelling
                        // the confirmation must not lose it. Deleted items are
                        // pruned from selection when the listing refreshes.
                        onDeleteSelection(selectedItems)
                    }
                    SelectionAction(Icons.Default.DriveFileRenameOutline, "Rename \u2022 ပြောင်း", actionPolicy.canManageSingleItem) {
                        selectedItems.singleOrNull()?.let(onManage)
                    }
                    if (selectedItems.size == 1 && selectedItems.single().isDirectory) {
                        val pinTarget = selectedItems.single()
                        SelectionAction(
                            Icons.Default.PushPin,
                            if (pinTarget.doc.uri.toString() in pinnedUris) "Unpin" else "Pin"
                        ) {
                            onTogglePin(pinTarget)
                            selected = emptySet(); anchorIndex = -1
                        }
                    }
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Column(Modifier.fillMaxWidth().clickable { selectedMoreExpanded = true }.padding(vertical = 7.dp),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.MoreVert, null, modifier = Modifier.size(23.dp))
                            Spacer(Modifier.height(3.dp))
                            Text("More \u2022 နောက်ထပ်", style = MaterialTheme.typography.labelSmall, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        DropdownMenu(expanded = selectedMoreExpanded, onDismissRequest = { selectedMoreExpanded = false }) {
                            if (selectedItems.size == 1 && selectedItems.single().isDirectory) {
                                val pinTarget = selectedItems.single()
                                val isPinned = pinTarget.doc.uri.toString() in pinnedUris
                                DropdownMenuItem(
                                    text = { Text(if (isPinned) "Unpin folder" else "Pin folder to top") },
                                    leadingIcon = { Icon(Icons.Default.PushPin, null) },
                                    onClick = {
                                        selectedMoreExpanded = false
                                        onTogglePin(pinTarget)
                                        selected = emptySet(); anchorIndex = -1
                                    }
                                )
                            }
                            DropdownMenuItem(text = { Text("Share \u2022 မျှဝေရန်") }, leadingIcon = { Icon(Icons.Default.Share, null) }, enabled = actionPolicy.canShare && selectedItems.isNotEmpty(), onClick = {
                                selectedMoreExpanded = false
                                runCatching {
                                    // file:// URIs are rejected by other apps
                                    // (FileUriExposedException); hand out a
                                    // FileProvider content:// URI instead.
                                    // content:// (SAF) URIs pass through as-is.
                                    val uris = selectedItems.map { item ->
                                        val uri = item.doc.uri
                                        if (uri.scheme == "file") {
                                            FileProvider.getUriForFile(
                                                context,
                                                context.packageName + ".fileprovider",
                                                File(uri.path ?: error("Invalid file path"))
                                            )
                                        } else uri
                                    }
                                    val shareIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                                        type = "*/*"
                                        putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
                                        clipData = ClipData.newUri(context.contentResolver, "Shared files", uris.first()).apply {
                                            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                                        }
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(shareIntent, "Share ${uris.size} files"))
                                }.onFailure { android.widget.Toast.makeText(context, "Share failed: ${it.message ?: "Unknown error"}", android.widget.Toast.LENGTH_SHORT).show() }
                            })
                            DropdownMenuItem(text = { Text("Open / Play") }, leadingIcon = { Icon(Icons.Default.PlayArrow, null) }, enabled = actionPolicy.canOpen, onClick = {
                                selectedMoreExpanded = false; selectedItems.singleOrNull()?.let { openPreview(it) }
                            })
                            if (selectedItems.size == 1 && !selectedItems.single().isDirectory &&
                                isEditableTextFile(selectedItems.single().name, selectedItems.single().mimeType)) {
                                DropdownMenuItem(text = { Text("Edit") }, leadingIcon = { Icon(Icons.Default.Edit, null) }, onClick = {
                                    selectedMoreExpanded = false
                                    val target = selectedItems.single()
                                    selected = emptySet(); anchorIndex = -1
                                    onPreviewQueue(emptyList())
                                    onPreview(target)
                                })
                            }
                            DropdownMenuItem(text = { Text("Properties") }, leadingIcon = { Icon(Icons.Default.Info, null) }, enabled = actionPolicy.canManageSingleItem, onClick = {
                                selectedMoreExpanded = false; selectedItems.singleOrNull()?.let(onManage)
                            })
                            DropdownMenuItem(text = { Text("Rename") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, enabled = selectedItems.size == 1, onClick = {
                                selectedMoreExpanded = false; selectedItems.singleOrNull()?.let(onManage)
                            })
                            DropdownMenuItem(text = { Text("Delete \u2022 ဖျက်ရန်") }, leadingIcon = { Icon(Icons.Default.DeleteOutline, null, tint = MaterialTheme.colorScheme.error) }, enabled = selectedItems.isNotEmpty(), onClick = {
                                selectedMoreExpanded = false
                                onDeleteSelection(selectedItems)
                            })
                            DropdownMenuItem(text = { Text("Copy to clipboard \u2022 ကူးရန်") }, leadingIcon = { Icon(Icons.Default.ContentCopy, null) }, enabled = selectedItems.isNotEmpty(), onClick = { selectedMoreExpanded = false; onCopy(selectedItems.map { it.doc.uri }) })
                            DropdownMenuItem(text = { Text("Move to clipboard \u2022 ရွှေ့ရန်") }, leadingIcon = { Icon(Icons.Default.DriveFileMove, null) }, enabled = selectedItems.isNotEmpty(), onClick = { selectedMoreExpanded = false; onCut(selectedItems.map { it.doc.uri }) })
                            DropdownMenuItem(text = { Text("Invert selection") }, leadingIcon = { Icon(Icons.Default.Flip, null) }, onClick = {
                                selectedMoreExpanded = false
                                selected = visible.map { it.doc.uri.toString() }.filterNot { it in selected }.toSet()
                            })
                            DropdownMenuItem(text = { Text("Batch Rename") }, leadingIcon = { Icon(Icons.Default.DriveFileRenameOutline, null) }, enabled = selectedItems.size > 1, onClick = {
                                selectedMoreExpanded = false
                                batchRenameOpen = true
                            })
                            DropdownMenuItem(text = { Text("Create ZIP") }, leadingIcon = { Icon(Icons.Default.FolderZip, null) }, enabled = selectedItems.isNotEmpty(), onClick = {
                                selectedMoreExpanded = false
                                zipItems = selectedItems.toList()
                                zipArchiveName = "Archive.zip"
                                zipDestination = pane.stack.lastOrNull()
                                zipDestinationRoot = pane.root ?: pane.stack.firstOrNull()
                                zipDestinationStack = pane.stack.toList()
                                zipCreateOpen = true
                            })
                            DropdownMenuItem(text = { Text("Extract ZIP here") }, leadingIcon = { Icon(Icons.Default.Unarchive, null) }, enabled = selectedItems.size == 1 && (selectedItems.singleOrNull()?.name?.endsWith(".zip", true) == true || selectedItems.singleOrNull()?.mimeType?.contains("zip", true) == true), onClick = {
                                selectedMoreExpanded = false
                                val archive = selectedItems.single()
                                val destination = pane.stack.lastOrNull()
                                if (destination == null) onMessage("Open a destination folder first.")
                                else zipScope.launch {
                                    val result = withContext(Dispatchers.IO) { runCatching { ZipArchiveOperations.extract(context, archive, destination) } }
                                    onMessage(result.fold({ "Extracted $it entries." }, { "ZIP extraction failed: ${it.message ?: "Unknown error"}" }))
                                    onRefresh()
                                }
                            })
                        }
                    }
                }
            }
        }
    }
    if (batchRenameOpen) {
        BatchRenameDialog(
            items = selectedItems,
            parent = pane.stack.lastOrNull(),
            onDismiss = { batchRenameOpen = false },
            onDone = { result ->
                batchRenameOpen = false
                onMessage(result)
                onRefresh()
            }
        )
    }
}

@Composable
private fun BatchRenameDialog(
    items: List<BrowserItem>,
    parent: DocumentFile?,
    onDismiss: () -> Unit,
    onDone: (String) -> Unit
) {
    var prefix by remember { mutableStateOf("") }
    var suffix by remember { mutableStateOf("") }
    var startText by remember { mutableStateOf("1") }
    var running by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("Batch Rename (" + items.size + " items)") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(prefix, { prefix = it }, label = { Text("Prefix") }, singleLine = true)
                OutlinedTextField(suffix, { suffix = it }, label = { Text("Suffix") }, singleLine = true)
                OutlinedTextField(startText, { startText = it.filter(Char::isDigit).take(6) }, label = { Text("Start number") }, singleLine = true)
                Text("Current order is used. File extensions are preserved.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton(enabled = !running && items.size > 1, onClick = {
                val start = startText.toIntOrNull() ?: return@TextButton
                running = true
                scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching {
                            val folder = parent ?: error("Current folder is unavailable.")
                            val selectedUris = items.map { it.doc.uri }.toSet()
                            val reserved = folder.listFiles().filterNot { it.uri in selectedUris }.mapNotNull { it.name }.toMutableSet()
                            val names = items.mapIndexed { index, item ->
                                val old = item.name
                                val dot = old.lastIndexOf('.')
                                val hasExt = !item.isDirectory && dot > 0 && dot < old.lastIndex
                                val stem = if (hasExt) old.substring(0, dot) else old
                                val ext = if (hasExt) old.substring(dot) else ""
                                val next = prefix + stem + suffix + (start + index) + ext
                                val validation = InternalStoragePolicy.validateRenameName(next, old, reserved.toList())
                                if (validation != null) error(old + ": " + validation)
                                if (!reserved.add(next)) error("Duplicate target: " + next)
                                next
                            }
                            val token = java.util.UUID.randomUUID().toString().replace("-", "").take(10)
                            val staged = mutableListOf<Pair<BrowserItem, String>>()
                            try {
                                items.forEachIndexed { index, item ->
                                    val temp = ".pfm_tmp_" + token + "_" + index
                                    if (!item.doc.renameTo(temp)) error("Could not stage " + item.name)
                                    staged.add(item to temp)
                                }
                                items.forEachIndexed { index, item ->
                                    if (!item.doc.renameTo(names[index])) error("Could not finish rename to " + names[index])
                                }
                            } catch (failure: Throwable) {
                                staged.forEach { (item, _) -> runCatching { item.doc.renameTo(item.name) } }
                                throw failure
                            }
                            "Renamed " + items.size + " items successfully."
                        }
                    }
                    running = false
                    onDone(result.fold({ it }, { "Batch rename failed: " + (it.message ?: "Unknown error") }))
                }
            }) { Text(if (running) "Working…" else "Rename all") }
        },
        dismissButton = { TextButton(enabled = !running, onClick = onDismiss) { Text("Cancel") } }
    )
}




internal object ZipArchiveOperations {
    private const val BUFFER_SIZE = 64 * 1024
    private const val MAX_ENTRIES = 10_000
    private const val MAX_TOTAL_UNCOMPRESSED = 1024L * 1024L * 1024L
    private const val MAX_SINGLE_FILE = 512L * 1024L * 1024L

    fun create(context: android.content.Context, items: List<BrowserItem>, destination: Uri): Int {
        require(items.isNotEmpty()) { "Select at least one file or folder." }
        val resolver = context.contentResolver
        val output = resolver.openOutputStream(destination, "wt") ?: error("Cannot open ZIP destination.")
        var count = 0
        var entryCount = 0
        ZipOutputStream(BufferedOutputStream(output, BUFFER_SIZE)).use { zip ->
            val visited = mutableSetOf<String>()
            fun add(item: DocumentFile, path: String) {
                if (!visited.add(item.uri.toString())) return
                entryCount++
                require(entryCount <= MAX_ENTRIES) { "Archive contains too many entries." }
                val entryName = path.trimStart('/')
                if (item.isDirectory) {
                    zip.putNextEntry(ZipEntry(if (entryName.endsWith('/')) entryName else "$entryName/"))
                    zip.closeEntry()
                    item.listFiles().sortedBy { it.name?.lowercase().orEmpty() }.forEach { child ->
                        val childName = child.name ?: error("A source item has no name.")
                        validateSegment(childName)
                        add(child, "$entryName/$childName")
                    }
                } else {
                    val name = item.name ?: error("A source item has no name.")
                    validateSegment(name)
                    zip.putNextEntry(ZipEntry(entryName))
                    resolver.openInputStream(item.uri)?.use { input ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            zip.write(buffer, 0, read)
                        }
                    } ?: error("Cannot read $name")
                    zip.closeEntry()
                    count++
                }
            }
            val rootNames = mutableSetOf<String>()
            items.forEach { item ->
                val name = item.name
                validateSegment(name)
                require(rootNames.add(name.lowercase())) { "Selected items contain duplicate names." }
                add(item.doc, name)
            }
        }
        return count
    }

    fun extract(context: android.content.Context, archive: BrowserItem, destination: DocumentFile, displayName: String = archive.name): Int {
        require(destination.isDirectory) { "Choose a destination folder." }
        val baseName = displayName.substringBeforeLast('.', displayName).ifBlank { "Extracted" }
        validateSegment(baseName)
        require(destination.findFile(baseName) == null) { "Destination folder already exists: $baseName" }
        val root = destination.createDirectory(baseName) ?: error("Cannot create extraction folder.")
        var entries = 0
        var totalBytes = 0L
        val seen = mutableSetOf<String>()
        try {
            val input = context.contentResolver.openInputStream(archive.doc.uri) ?: error("Cannot read ZIP archive.")
            ZipInputStream(BufferedInputStream(input, BUFFER_SIZE)).use { zip ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    entries++
                    require(entries <= MAX_ENTRIES) { "ZIP has too many entries." }
                    val raw = entry.name
                    require(raw.isNotBlank() && !raw.startsWith('/') && !raw.startsWith('\\')) { "Unsafe ZIP entry path." }
                    require(!raw.contains('\\') && !Regex("^[A-Za-z]:").containsMatchIn(raw)) { "Unsafe ZIP entry path." }
                    val isDirectory = entry.isDirectory || raw.endsWith('/')
                    val segments = raw.split('/').filter { it.isNotEmpty() }
                    require(segments.isNotEmpty() && segments.none { it == "." || it == ".." }) { "ZIP contains path traversal." }
                    segments.forEach(::validateSegment)
                    val normalized = segments.joinToString("/")
                    require(seen.add(normalized.lowercase())) { "ZIP contains duplicate paths: $normalized" }
                    var parent = root
                    segments.dropLast(1).forEach { segment ->
                        parent = parent.findFile(segment) ?: parent.createDirectory(segment)
                            ?: error("Cannot create folder: $segment")
                        require(parent.isDirectory) { "ZIP path conflicts with an existing file." }
                    }
                    val leaf = segments.last()
                    require(parent.findFile(leaf) == null) { "Duplicate destination: $normalized" }
                    if (isDirectory) {
                        parent.createDirectory(leaf) ?: error("Cannot create folder: $normalized")
                    } else {
                        val mime = android.webkit.MimeTypeMap.getSingleton()
                            .getMimeTypeFromExtension(leaf.substringAfterLast('.', "").lowercase())
                            ?: "*/*"
                        val target = parent.createFile(mime, leaf) ?: error("Cannot create file: $normalized")
                        context.contentResolver.openOutputStream(target.uri, "w")?.use { output ->
                            var entryBytes = 0L
                            while (true) {
                                val read = zip.read(buffer)
                                if (read < 0) break
                                entryBytes += read
                                totalBytes += read
                                require(entryBytes <= MAX_SINGLE_FILE) { "ZIP entry exceeds the 512 MB safety limit." }
                                require(totalBytes <= MAX_TOTAL_UNCOMPRESSED) { "ZIP expands beyond the 1 GB safety limit." }
                                output.write(buffer, 0, read)
                            }
                        } ?: error("Cannot write file: $normalized")
                    }
                    zip.closeEntry()
                }
            }
        } catch (failure: Throwable) {
            runCatching { deleteRecursively(root) }
            throw failure
        }
        return entries
    }

    private fun validateSegment(name: String) {
        require(name.isNotBlank() && name != "." && name != "..") { "Invalid archive path segment." }
        require(name.length <= 255 && name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }) {
            "Archive contains an invalid file name."
        }
    }

    private fun deleteRecursively(file: DocumentFile) {
        if (file.isDirectory) file.listFiles().forEach(::deleteRecursively)
        file.delete()
    }
}

private object ThumbnailMemoryCache {
    private val cache = object : android.util.LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    fun get(key: String): Bitmap? = synchronized(cache) { cache.get(key) }
    fun put(key: String, bitmap: Bitmap) { synchronized(cache) { cache.put(key, bitmap) } }
}

@Composable
private fun MediaFileThumbnail(uri: Uri, modifier: Modifier = Modifier, mimeType: String = "") {
    val context = LocalContext.current
    // Include file size/modified so a replaced file does not reuse a stale
    // thumbnail for the same URI.
    val cacheKey = remember(uri) {
        if (uri.scheme == "file") {
            val file = uri.path?.let { File(it) }
            uri.toString() + "|" + (file?.length() ?: -1L) + "|" + (file?.lastModified() ?: -1L)
        } else {
            uri.toString()
        }
    }
    var bitmap by remember(cacheKey) { mutableStateOf(ThumbnailMemoryCache.get(cacheKey)) }
    LaunchedEffect(cacheKey, mimeType) {
        if (bitmap == null) {
            val loaded = withContext(Dispatchers.IO) {
                runCatching {
                    when {
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && uri.scheme == "content" ->
                            context.contentResolver.loadThumbnail(uri, Size(320, 240), CancellationSignal())
                        uri.scheme == "file" && mimeType.startsWith("image/") -> {
                            // Decode bounds first and sample down to ~320px so a
                            // very large image cannot OOM the thumbnail loader.
                            val path = uri.path ?: error("Missing path")
                            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                            BitmapFactory.decodeFile(path, bounds)
                            var sampleSize = 1
                            val largestSide = maxOf(bounds.outWidth, bounds.outHeight)
                            while (largestSide / (sampleSize * 2) > 320) sampleSize *= 2
                            BitmapFactory.decodeFile(
                                path,
                                BitmapFactory.Options().apply { inSampleSize = sampleSize }
                            )
                        }
                        uri.scheme == "file" && mimeType.startsWith("video/") && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                            ThumbnailUtils.createVideoThumbnail(File(uri.path ?: error("Missing path")), Size(320, 240), CancellationSignal())
                        uri.scheme == "file" && mimeType.startsWith("video/") ->
                            ThumbnailUtils.createVideoThumbnail(uri.path ?: error("Missing path"), MediaStore.Images.Thumbnails.MINI_KIND)
                        else -> null
                    }
                }.getOrNull()
            }
            if (loaded != null) {
                ThumbnailMemoryCache.put(cacheKey, loaded)
                bitmap = loaded
            }
        }
    }
    if (bitmap != null) {
        Image(bitmap!!.asImageBitmap(), contentDescription = if (mimeType.startsWith("image/")) "Image thumbnail" else "Video thumbnail", contentScale = androidx.compose.ui.layout.ContentScale.Crop, modifier = modifier)
    } else {
        Box(modifier.background(Color(0xFF78AEF5)), contentAlignment = Alignment.Center) {
            Icon(if (mimeType.startsWith("image/")) Icons.Default.Image else Icons.Default.PlayCircleFilled, contentDescription = if (mimeType.startsWith("image/")) "Image" else "Video", tint = Color.White, modifier = Modifier.size(34.dp))
        }
    }
}

private data class FolderTransferFile(val uri: Uri, val relativePath: List<String>, val name: String, val size: Long)

private fun collectFolderTransferFiles(context: android.content.Context, sourceRootUri: Uri?, selectedUri: Uri): List<FolderTransferFile> {
    if (isProtectedInternalUri(selectedUri)) return emptyList()
    val result = mutableListOf<FolderTransferFile>()
    if (selectedUri.scheme == "file") {
        val selected = File(selectedUri.path ?: return emptyList())
        fun walk(file: File, path: List<String>) {
            if (!file.exists() || isProtectedInternalUri(Uri.fromFile(file))) return
            if (file.isDirectory) file.listFiles()?.sortedBy { it.name.lowercase() }?.forEach { child ->
                walk(child, if (path.isEmpty()) listOf(child.name) else path + child.name)
            } else if (file.isFile) {
                result += FolderTransferFile(Uri.fromFile(file), path.dropLast(1), file.name, file.length().coerceAtLeast(0L))
            }
        }
        walk(selected, if (selected.isDirectory) listOf(selected.name) else emptyList())
        return result
    }
    val rootUri = sourceRootUri ?: return emptyList()
    val root = runCatching { DocumentFile.fromTreeUri(context, rootUri) }.getOrNull() ?: return emptyList()
    fun find(node: DocumentFile): DocumentFile? {
        if (node.uri == selectedUri) return node
        if (!node.isDirectory) return null
        return node.listFiles().firstNotNullOfOrNull { child -> find(child) }
    }
    val selected = find(root) ?: return emptyList()
    fun walk(doc: DocumentFile, path: List<String>) {
        if (!doc.exists() || isProtectedInternalUri(doc.uri)) return
        if (doc.isDirectory) {
            doc.listFiles().sortedBy { it.name?.lowercase().orEmpty() }.forEach { child ->
                walk(child, if (path.isEmpty()) listOf(child.name ?: "Folder") else path + (child.name ?: "Folder"))
            }
        } else {
            result += FolderTransferFile(doc.uri, path.dropLast(1), doc.name ?: "file", doc.length().coerceAtLeast(0L))
        }
    }
    walk(selected, if (selected.isDirectory) listOf(selected.name ?: "Folder") else emptyList())
    return result
}

private fun isProtectedInternalUri(uri: Uri): Boolean {
    return when (uri.scheme) {
        "file" -> {
            val path = runCatching { File(uri.path ?: return false).canonicalPath }.getOrDefault("")
            InternalStoragePolicy.isProtectedPath(path)
        }
        "content" -> {
            val ids = buildList {
                runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()?.let(::add)
                runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()?.let(::add)
            }
            ids.any(InternalStoragePolicy::isProtectedDocumentId)
        }
        else -> false
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble(); var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return DecimalFormat("#,##0.##").format(value) + " " + units[index]
}




@Composable
private fun GlobalSearchDialog(
    onDismiss: () -> Unit,
    onOpenFile: (BrowserItem) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<BrowserItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        val term = query.trim()
        results = emptyList()
        error = null
        searched = false
        if (term.length < 2) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(300)
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val projection = mutableListOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                )
                val hasRelativePath = android.os.Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
                if (hasRelativePath) projection.add(MediaStore.MediaColumns.RELATIVE_PATH)
                val collection = MediaStore.Files.getContentUri("external")
                val found = mutableListOf<BrowserItem>()
                context.contentResolver.query(
                    collection,
                    projection.toTypedArray(),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\'",
                    arrayOf("%${term.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")}%"),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modifiedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    while (cursor.moveToNext() && found.size < 200) {
                        val id = cursor.getLong(idIndex)
                        val name = cursor.getString(nameIndex) ?: continue
                        val uri = ContentUris.withAppendedId(collection, id)
                        val doc = DocumentFile.fromSingleUri(context, uri) ?: continue
                        found.add(BrowserItem(doc, false, cursor.getLong(sizeIndex).coerceAtLeast(0L), cursor.getLong(modifiedIndex) * 1000L, cursor.getString(mimeIndex)))
                    }
                }
                found
            }
        }
        outcome.onSuccess { results = it }.onFailure { error = it.message ?: "Search failed" }
        searching = false
        searched = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Global Search") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search all indexed shared files") },
                    leadingIcon = { Icon(Icons.Default.Search, null) }
                )
                Text("Searches indexed files in shared storage. Results are limited to 200.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    searching -> Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    error != null -> Text("Search error: $error", color = MaterialTheme.colorScheme.error)
                    query.trim().length < 2 -> Text("Enter at least 2 characters to search.")
                    searched && results.isEmpty() -> Text("No matching indexed files found.")
                    else -> LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(results, key = { it.doc.uri.toString() }) { item ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onOpenFile(item) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                ProFileIcon(fileName = item.name, mimeType = item.mimeType ?: item.doc.type, size = 42.dp)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${formatBytes(item.size)} • ${item.mimeType ?: "File"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
