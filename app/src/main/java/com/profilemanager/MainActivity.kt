package com.profilemanager

import android.net.Uri
import android.provider.DocumentsContract
import android.os.Bundle
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.content.Intent
import android.provider.Settings
import android.widget.MediaController
import android.widget.ImageView
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.viewinterop.AndroidView
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DecimalFormat
import java.io.File

private data class BrowserItem(val doc: DocumentFile, val isDirectory: Boolean, val size: Long, val modified: Long) {
    val name: String get() = doc.name ?: "Unnamed"
}
private data class PaneState(val root: DocumentFile? = null, val stack: List<DocumentFile> = emptyList(), val items: List<BrowserItem> = emptyList(), val loading: Boolean = false)
private enum class Pane { SOURCE, PHONE }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { ProFileManagerApp() }
    }
}

@OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)
@Composable
private fun ProFileManagerApp() {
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
    var gridMode by remember { mutableStateOf(true) }
    var search by remember { mutableStateOf("") }
    var clipboard by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var cutMode by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<BrowserItem?>(null) }
    var history by remember { mutableStateOf<List<TransferJob>>(emptyList()) }
    var freeBytes by remember { mutableLongStateOf(runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)) }
    var sourceScanToken by remember { mutableIntStateOf(0) }
    var phoneScanToken by remember { mutableIntStateOf(0) }
    var message by remember { mutableStateOf("Choose a USB/SD folder and an Internal Storage folder.") }
    var details by remember { mutableStateOf<TransferJob?>(null) }
    var manageItem by remember { mutableStateOf<BrowserItem?>(null) }
    var deleteConfirmItem by remember { mutableStateOf<BrowserItem?>(null) }
    var renameText by remember { mutableStateOf("") }

    fun updatePane(which: Pane, value: PaneState) {
        if (which == Pane.SOURCE) source = value else phone = value
    }
    fun scan(which: Pane, folder: DocumentFile, root: DocumentFile, stack: List<DocumentFile>) {
        val token = if (which == Pane.SOURCE) ++sourceScanToken else ++phoneScanToken
        updatePane(which, if (which == Pane.SOURCE) source.copy(loading = true) else phone.copy(loading = true))
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    if (isProtectedInternalUri(folder.uri)) throw SecurityException("Android/data and Android/obb are restricted.")
                    folder.listFiles().map { doc ->
                        BrowserItem(doc, doc.isDirectory, if (doc.isDirectory) 0L else doc.length().coerceAtLeast(0L), doc.lastModified())
                    }.sortedWith(compareBy<BrowserItem> { !it.isDirectory }.thenBy { it.name.lowercase() })
                }
            }
            val latestToken = if (which == Pane.SOURCE) sourceScanToken else phoneScanToken
            if (token != latestToken) return@launch
            val current = PaneState(root, stack, result.getOrDefault(emptyList()), false)
            updatePane(which, current)
            message = result.fold({ "${folder.name ?: "Folder"} • ${it.size} items" }, { "Cannot read folder: ${it.message}" })
        }
    }

    fun openInternalRoot() {
        val root = DocumentFile.fromFile(Environment.getExternalStorageDirectory())
        scan(Pane.PHONE, root, root, listOf(root))
        activePane = Pane.PHONE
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
        if (uri != null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE).edit().putString("source_tree_uri", uri.toString()).apply()
            val root = DocumentFile.fromTreeUri(context, uri) ?: error("Cannot open source folder")
            scan(Pane.SOURCE, root, root, listOf(root))
            activePane = Pane.SOURCE
        }.onFailure { message = "Source permission failed: ${it.message}" }
    }
    val allFilesAccessLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            val rootFile = Environment.getExternalStorageDirectory()
            val root = DocumentFile.fromFile(rootFile)
            scan(Pane.PHONE, root, root, listOf(root))
            activePane = Pane.PHONE
            message = "Internal Shared Storage access granted."
        } else {
            message = "All files access was not granted. Internal storage browsing remains limited."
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

    LaunchedEffect(Unit) {
        val prefs = context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
        when {
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager() -> openInternalRoot()
            Build.VERSION.SDK_INT <= Build.VERSION_CODES.P -> {
                val granted = context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED &&
                    context.checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (granted) openInternalRoot()
            }
        }
        prefs.getString("source_tree_uri", null)?.let { saved ->
            runCatching {
                val uri = Uri.parse(saved)
                val root = DocumentFile.fromTreeUri(context, uri) ?: error("Saved source folder is unavailable")
                scan(Pane.SOURCE, root, root, listOf(root))
            }.onFailure { message = "Reconnect/select USB or SD folder: ${it.message}" }
        }
        if (phone.root == null) {
            prefs.getString("phone_tree_uri", null)?.let { saved ->
                runCatching {
                val uri = Uri.parse(saved)
                val root = DocumentFile.fromTreeUri(context, uri) ?: error("Saved phone folder is unavailable")
                scan(Pane.PHONE, root, root, listOf(root))
                }.onFailure { message = "Select Phone Storage folder again: ${it.message}" }
            }
        }
        while (true) {
            history = TransferQueue.all(context)
            freeBytes = runCatching { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }.getOrDefault(0L)
            delay(1200)
        }
    }

    fun pasteTo(which: Pane) {
        val target = if (which == Pane.SOURCE) source.stack.lastOrNull() else phone.stack.lastOrNull()
        if (target == null || clipboard.isEmpty()) {
            message = "Choose a destination folder and copy/cut files first."
            return
        }
        if (isProtectedInternalUri(target.uri)) {
            message = "Android/data and Android/obb are restricted destinations."
            return
        }
        if (which != Pane.PHONE) {
            message = "Transfers are currently directed to Phone Storage to preserve verified-copy safety."
            return
        }
        val items = clipboard.toList()
        val move = cutMode
        scope.launch {
            val files = withContext(Dispatchers.IO) {
                items.mapNotNull { uri ->
                    runCatching {
                        val doc = if (uri.scheme == "file") uri.path?.let { DocumentFile.fromFile(File(it)) } else DocumentFile.fromSingleUri(context, uri)
                        if (doc != null && doc.exists() && !doc.isDirectory && !isProtectedInternalUri(uri)) {
                            Triple(uri, doc.name ?: "file", doc.length().coerceAtLeast(0L))
                        } else null
                    }.getOrNull()
                }
            }
            if (files.isEmpty()) {
                message = "The selected source files are no longer available. Reconnect the drive and select them again."
                return@launch
            }
            val requiredBytes = files.fold(0L) { total, file ->
                if (Long.MAX_VALUE - total < file.third) Long.MAX_VALUE else total + file.third
            }
            val availableBytes = runCatching {
                withContext(Dispatchers.IO) { StatFs(Environment.getDataDirectory().absolutePath).availableBytes }
            }.getOrDefault(0L)
            val reserveBytes = 128L * 1024L * 1024L
            val requiredWithReserve = if (requiredBytes > Long.MAX_VALUE - reserveBytes) Long.MAX_VALUE else requiredBytes + reserveBytes
            if (availableBytes <= reserveBytes || requiredBytes > availableBytes - reserveBytes) {
                message = "Not enough phone storage for this batch. Need ${formatBytes(requiredWithReserve)} including safety reserve; available ${formatBytes(availableBytes)}."
                return@launch
            }
            val rootUri = phone.root?.uri ?: run {
                message = "Choose Phone Storage again; its root folder is unavailable."
                return@launch
            }
            val grantedTreeUri = if (rootUri.scheme == "file") rootUri else {
                val authority = rootUri.authority ?: run {
                    message = "Destination provider is unavailable."
                    return@launch
                }
                DocumentsContract.buildTreeDocumentUri(authority, DocumentsContract.getTreeDocumentId(rootUri))
            }
            val destinationPath = phone.stack.drop(1).map { it.name ?: "" }
            if (destinationPath.any { it.isBlank() }) {
                message = "Cannot resolve the selected destination folder path."
                return@launch
            }
            var added = 0
            for ((uri, name, size) in files) {
                runCatching {
                    TransferQueue.enqueue(context, uri, grantedTreeUri, destinationPath, name, size, moveAfterCopy = move)
                }.onSuccess { added++ }
            }
            message = "$added file(s) queued. SHA-256 verification runs before finalizing."
            clipboard = emptyList()
            cutMode = false
            if (move) message += " Source files will be deleted only after verified copy completes."
            history = TransferQueue.all(context)
        }
    }

    MaterialTheme(colorScheme = lightColorScheme(primary = Color(0xFF2475E8), secondary = Color(0xFF4C91F2), background = Color.White, surface = Color.White)) {
      ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
          ModalDrawerSheet {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
              Text("Pro File Manager", style = MaterialTheme.typography.titleLarge, color = Color(0xFF2475E8))
              Text("Offline • Local storage", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            HorizontalDivider()
            listOf("Local", "USB / SD", "Transfers").forEach { entry ->
              NavigationDrawerItem(
                label = { Text(entry) },
                selected = (entry == "Local" && selectedTab == 0 && activePane == Pane.PHONE) ||
                  (entry == "USB / SD" && selectedTab == 0 && activePane == Pane.SOURCE) ||
                  (entry == "Transfers" && selectedTab == 1),
                onClick = {
                  when (entry) {
                    "Local" -> { selectedTab = 0; activePane = Pane.PHONE }
                    "USB / SD" -> { selectedTab = 0; activePane = Pane.SOURCE; if (source.root == null) sourcePicker.launch(null) }
                    "Transfers" -> selectedTab = 1
                  }
                  scope.launch { drawerState.close() }
                },
                modifier = Modifier.padding(horizontal = 10.dp)
              )
            }
          }
        }
      ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = { IconButton(onClick = { scope.launch { drawerState.open() } }) { Icon(Icons.Default.Menu, contentDescription = "Open navigation") } },
                    title = {
                      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Icon(Icons.Default.Home, contentDescription = "Home", tint = Color.White)
                        Surface(color = Color.White.copy(alpha = 0.16f), shape = MaterialTheme.shapes.large) {
                          Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Smartphone, null, tint = Color.White, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp)); Text(if (activePane == Pane.PHONE) "Local" else "USB / SD", color = Color.White)
                          }
                        }
                      }
                    },
                    actions = {
                      IconButton(onClick = { search = if (search.isBlank()) " " else "" }) { Icon(Icons.Default.Search, contentDescription = "Search") }
                      Box {
                        IconButton(onClick = { overflowExpanded = true }) { Icon(Icons.Default.MoreVert, contentDescription = "More") }
                        DropdownMenu(expanded = overflowExpanded, onDismissRequest = { overflowExpanded = false }) {
                          listOf("New", "Refresh", "View", "Windows", "File Analyzer", "History").forEach { action ->
                            DropdownMenuItem(text = { Text(action) }, onClick = {
                              overflowExpanded = false
                              when (action) {
                                "Refresh" -> { val pane = if (activePane == Pane.PHONE) phone else source; pane.stack.lastOrNull()?.let { scan(activePane, it, pane.root ?: it, pane.stack) } }
                                "View" -> gridMode = !gridMode
                                "History" -> selectedTab = 1
                                "New" -> message = "New folder creation will be added in the next UI pass."
                                "Windows" -> message = "Dual-pane mode is available in landscape."
                                "File Analyzer" -> message = "File Analyzer is planned for a later update."
                              }
                            })
                          }
                        }
                      }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = Color(0xFF2475E8), titleContentColor = Color.White, navigationIconContentColor = Color.White, actionIconContentColor = Color.White)
                )
            },
            bottomBar = {
                NavigationBar {
                    NavigationBarItem(selected = selectedTab == 0, onClick = { selectedTab = 0 }, icon = { Icon(Icons.Default.Folder, null) }, label = { Text("Files") })
                    NavigationBarItem(selected = selectedTab == 1, onClick = { selectedTab = 1 }, icon = { Icon(Icons.Default.SwapVert, null) }, label = { Text("Transfers") })
                }
            }
        ) { padding ->
            if (selectedTab == 1) {
                LazyColumn(Modifier.fillMaxSize().padding(padding).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text("Transfer Queue", style = MaterialTheme.typography.titleLarge); Text(message, style = MaterialTheme.typography.bodySmall) }
                    items(history, key = { it.id }) { job ->
                        Card(Modifier.fillMaxWidth().clickable { details = job }) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) { Text(job.fileName, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis); AssistChip(onClick = { details = job }, label = { Text(job.state) }) }
                                LinearProgressIndicator(progress = { job.progress.coerceIn(0,100) / 100f }, modifier = Modifier.fillMaxWidth())
                                Text("${job.progress}% • ${formatBytes(job.size)} • ${job.message}", style = MaterialTheme.typography.bodySmall)
                                if (job.state == "Queued" || job.state == "Running") TextButton(onClick = { TransferQueue.cancel(context, job); history = TransferQueue.all(context) }) { Text("Cancel") }
                                if (job.state in setOf("Failed","Interrupted","Cancelled")) TextButton(onClick = { TransferQueue.retry(context, job); history = TransferQueue.all(context) }) { Text("Retry") }
                            }
                        }
                    }
                    if (history.isEmpty()) item { Text("No transfers yet.") }
                }
            } else {
                Column(Modifier.fillMaxSize().padding(padding).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(onClick = { sourcePicker.launch(null) }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Usb, null); Spacer(Modifier.width(4.dp)); Text("USB / SD", maxLines = 1) }
                        OutlinedButton(onClick = { requestAllFilesAccess() }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Smartphone, null); Spacer(Modifier.width(4.dp)); Text(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) "Refresh Internal" else "Internal Storage", maxLines = 1) }
                    }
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
                                Button(onClick = { requestAllFilesAccess() }, modifier = Modifier.fillMaxWidth()) { Text("Grant / Open Internal Storage") }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    TextButton(onClick = { phonePicker.launch(null) }) { Text("Choose a folder instead (limited access)") }
                                }
                            }
                        }
                    }
                    OutlinedTextField(value = search, onValueChange = { search = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search this folder") }, leadingIcon = { Icon(Icons.Default.Search, null) })
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(if (clipboard.isEmpty()) "Clipboard empty" else "${clipboard.size} item(s) • ${if (cutMode) "Cut" else "Copy"}", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                        TextButton(onClick = { clipboard = emptyList(); cutMode = false }) { Text("Clear") }
                        Button(onClick = { pasteTo(Pane.PHONE) }, enabled = clipboard.isNotEmpty() && phone.stack.isNotEmpty()) { Text("Paste to Phone") }
                    }
                    if (landscape) {
                        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PaneBrowser("USB / SD", source, Pane.SOURCE, activePane == Pane.SOURCE, gridMode, search,
                                onActivate = { activePane = Pane.SOURCE }, onOpen = { scan(Pane.SOURCE, it, source.root ?: it, source.stack + it) },
                                onUp = { if (source.stack.size > 1) scan(Pane.SOURCE, source.stack[source.stack.lastIndex - 1], source.root!!, source.stack.dropLast(1)) },
                                onCopy = { clipboard = it; cutMode = false; message = "${it.size} item(s) copied" },
                                onCut = { clipboard = it; cutMode = true; message = "Cut selection staged for verified move." },
                                onPreview = { preview = it }, onManage = { activePane = Pane.SOURCE; manageItem = it; renameText = it.name },
                                modifier = Modifier.weight(1f))
                            PaneBrowser("PHONE STORAGE", phone, Pane.PHONE, activePane == Pane.PHONE, gridMode, search,
                                onActivate = { activePane = Pane.PHONE }, onOpen = { scan(Pane.PHONE, it, phone.root ?: it, phone.stack + it) },
                                onUp = { if (phone.stack.size > 1) scan(Pane.PHONE, phone.stack[phone.stack.lastIndex - 1], phone.root!!, phone.stack.dropLast(1)) },
                                onCopy = { clipboard = it; cutMode = false }, onCut = { clipboard = it; cutMode = true },
                                onPreview = { preview = it }, onManage = { activePane = Pane.PHONE; manageItem = it; renameText = it.name }, modifier = Modifier.weight(1f))
                        }
                    } else {
                        TabRow(selectedTabIndex = if (activePane == Pane.SOURCE) 0 else 1) {
                            Tab(selected = activePane == Pane.SOURCE, onClick = { activePane = Pane.SOURCE }, text = { Text("USB / SD") })
                            Tab(selected = activePane == Pane.PHONE, onClick = { activePane = Pane.PHONE }, text = { Text("Phone Storage") })
                        }
                        val pane = if (activePane == Pane.SOURCE) source else phone
                        PaneBrowser(if (activePane == Pane.SOURCE) "USB / SD" else "PHONE STORAGE", pane, activePane, true, gridMode, search,
                            onActivate = {}, onOpen = { doc -> val p = if (activePane == Pane.SOURCE) source else phone; scan(activePane, doc, p.root ?: doc, p.stack + doc) },
                            onUp = { val p = if (activePane == Pane.SOURCE) source else phone; if (p.stack.size > 1) scan(activePane, p.stack[p.stack.lastIndex - 1], p.root!!, p.stack.dropLast(1)) },
                            onCopy = { clipboard = it; cutMode = false; message = "${it.size} item(s) copied" },
                            onCut = { clipboard = it; cutMode = true; message = "Cut selection staged for verified move." },
                            onPreview = { preview = it }, onManage = { manageItem = it; renameText = it.name }, modifier = Modifier.weight(1f))
                    }
                    Text("Internal free: ${formatBytes(freeBytes)} • ${message}", style = MaterialTheme.typography.labelSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
      }
    }

    preview?.let { item ->
        val extension = item.name.substringAfterLast('.', "").lowercase()
        val isVideo = item.doc.type?.startsWith("video/") == true || extension in setOf("mp4","m4v","mov","3gp","webm","mkv","ts","mpeg","mpg")
        val isImage = item.doc.type?.startsWith("image/") == true || extension in setOf("jpg","jpeg","png","webp","gif","bmp","heic","heif")
        var speed by remember(item.doc.uri) { mutableFloatStateOf(1f) }
        var speedMenu by remember(item.doc.uri) { mutableStateOf(false) }
        var volume by remember(item.doc.uri) { mutableFloatStateOf(1f) }
        val player = remember(item.doc.uri, isVideo) {
            if (isVideo) ExoPlayer.Builder(context).build().apply {
                setMediaItem(MediaItem.fromUri(item.doc.uri))
                seekBackIncrementMs = 10_000
                seekForwardIncrementMs = 10_000
                prepare()
                playWhenReady = true
            } else null
        }
        DisposableEffect(player) { onDispose { player?.release() } }
        Dialog(onDismissRequest = { preview = null }, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
            Surface(Modifier.fillMaxSize(), color = Color.Black) {
                Column(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onClick = { preview = null }) { Icon(Icons.Default.Close, "Close viewer", tint = Color.White) }
                        Column(Modifier.weight(1f)) {
                            Text(item.name, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (isVideo) "VIDEO PLAYER • ${formatBytes(item.size)}" else "PHOTO VIEWER • ${formatBytes(item.size)}", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                        if (isVideo) {
                            Box {
                                TextButton(onClick = { speedMenu = true }) { Text("${speed}x", color = Color.White) }
                                DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                    listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f).forEach { value ->
                                        DropdownMenuItem(text = { Text("${value}x") }, onClick = {
                                            speed = value; player?.setPlaybackSpeed(value); speedMenu = false
                                        })
                                    }
                                }
                            }
                        }
                    }
                    if (isVideo && player != null) {
                        AndroidView(factory = { viewContext ->
                            PlayerView(viewContext).apply {
                                this.player = player
                                useController = true
                                controllerShowTimeoutMs = 3500
                                setShowSubtitleButton(true)
                                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                            }
                        }, update = { it.player = player }, modifier = Modifier.fillMaxWidth().weight(1f))
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VolumeUp, null, tint = Color.White)
                            Slider(value = volume, onValueChange = { volume = it; player.volume = it }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
                            Text("${(volume * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                        Text("10s skip • Playback speed • Subtitle tracks (when available) • Fit to screen", color = Color.LightGray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                    } else if (isImage) {
                        AndroidView(factory = { viewContext ->
                            ImageView(viewContext).apply {
                                scaleType = ImageView.ScaleType.FIT_CENTER
                                setBackgroundColor(android.graphics.Color.BLACK)
                                setImageURI(item.doc.uri)
                                contentDescription = item.name
                            }
                        }, update = { it.setImageURI(item.doc.uri) }, modifier = Modifier.fillMaxSize().weight(1f))
                        Text("Photo preview • ${item.name}", color = Color.LightGray, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.labelSmall)
                    } else {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.InsertDriveFile, null, tint = Color.White, modifier = Modifier.size(56.dp))
                            Text("Preview is not available for this file type.", color = Color.White)
                            Text(formatBytes(item.size), color = Color.LightGray)
                        }
                    }
                }
            }
        }
    }

    manageItem?.let { item ->
        AlertDialog(
            onDismissRequest = { manageItem = null },
            title = { Text("Manage \${item.name}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(if (item.isDirectory) "Folder" else "File")
                    OutlinedTextField(value = renameText, onValueChange = { renameText = it }, singleLine = true, label = { Text("New name") })
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val nextName = renameText.trim()
                    if (isProtectedInternalUri(item.doc.uri)) {
                        message = "Android/data and Android/obb are restricted."
                    } else {
                        scope.launch {
                            val validation = withContext(Dispatchers.IO) {
                                val parent = if (activePane == Pane.SOURCE) source.stack.lastOrNull() else phone.stack.lastOrNull()
                                val siblingNames = runCatching { parent?.listFiles()?.filter { it.uri != item.doc.uri }?.mapNotNull { it.name }.orEmpty() }.getOrDefault(emptyList())
                                InternalStoragePolicy.validateRenameName(nextName, item.name, siblingNames)
                            }
                            if (validation != null) {
                                message = validation
                                return@launch
                            }
                            val ok = withContext(Dispatchers.IO) { runCatching { item.doc.renameTo(nextName) }.getOrDefault(false) }
                            message = if (ok) "Renamed to $nextName" else "Rename failed; storage provider refused the operation."
                            val paneState = if (activePane == Pane.SOURCE) source else phone
                            paneState.stack.lastOrNull()?.let { scan(activePane, it, paneState.root ?: it, paneState.stack) }
                            manageItem = null
                        }
                    }
                }) { Text("Rename") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        if (isProtectedInternalUri(item.doc.uri)) {
                            message = "Android/data and Android/obb are restricted."
                            manageItem = null
                        } else {
                            deleteConfirmItem = item
                            manageItem = null
                        }
                    }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { manageItem = null }) { Text("Cancel") }
                }
            }
        )
    }

    deleteConfirmItem?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteConfirmItem = null },
            title = { Text(if (item.isDirectory) "Delete folder?" else "Delete file?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.name, style = MaterialTheme.typography.titleMedium)
                    Text(
                        if (item.isDirectory) "This will delete this folder and its contents. This action cannot be undone."
                        else "This file will be permanently deleted. This action cannot be undone.",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val target = item
                    deleteConfirmItem = null
                    if (isProtectedInternalUri(target.doc.uri)) {
                        message = "Android/data and Android/obb are restricted."
                    } else {
                        scope.launch {
                            val ok = withContext(Dispatchers.IO) {
                                runCatching { target.doc.exists() && target.doc.delete() }.getOrDefault(false)
                            }
                            message = if (ok) "Deleted \${target.name}" else "Delete failed; item may be protected, unavailable, or in use."
                            val paneState = if (activePane == Pane.SOURCE) source else phone
                            paneState.stack.lastOrNull()?.let { scan(activePane, it, paneState.root ?: it, paneState.stack) }
                        }
                    }
                }) { Text("Delete permanently", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { deleteConfirmItem = null }) { Text("Keep item") }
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

@Composable
private fun PaneBrowser(
    title: String, pane: PaneState, which: Pane, active: Boolean, grid: Boolean, search: String,
    onActivate: () -> Unit, onOpen: (DocumentFile) -> Unit, onUp: () -> Unit,
    onCopy: (List<Uri>) -> Unit, onCut: (List<Uri>) -> Unit, onPreview: (BrowserItem) -> Unit, onManage: (BrowserItem) -> Unit = {}, modifier: Modifier = Modifier
) {
    var selected by remember(which, pane.stack.lastOrNull()?.uri?.toString()) { mutableStateOf(setOf<String>()) }
    val selectedFiles = pane.items.filter { it.doc.uri.toString() in selected && !it.isDirectory }
    val visible = pane.items.filter { it.name.contains(search, true) }
    Card(modifier.fillMaxSize().clickable { onActivate() }, colors = CardDefaults.cardColors(containerColor = if (active) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface)) {
        Column(Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                IconButton(onClick = onUp, enabled = pane.stack.size > 1) { Icon(Icons.Default.ArrowUpward, "Up") }
            }
            Text(pane.stack.joinToString(" / ") { it.name ?: "Root" }.ifBlank { "Select storage folder" }, style = MaterialTheme.typography.labelSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${visible.size} items", Modifier.weight(1f), style = MaterialTheme.typography.labelSmall)
                TextButton(onClick = { selected = visible.filter { !it.isDirectory }.map { it.doc.uri.toString() }.toSet() }) { Text("All") }
                TextButton(onClick = { selected = emptySet() }) { Text("None") }
            }
            if (pane.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (grid) {
                LazyVerticalGrid(columns = GridCells.Fixed(4), modifier = Modifier.weight(1f), contentPadding = PaddingValues(2.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    gridItems(visible, key = { it.doc.uri.toString() }) { item ->
                        val checked = item.doc.uri.toString() in selected
                        Card(colors = CardDefaults.cardColors(containerColor = if (checked) Color(0xFFDCEBFF) else Color.Transparent), elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)) {
                            Column(Modifier.fillMaxWidth().clickable {
                                if (item.isDirectory) onOpen(item.doc) else selected = if (checked) selected - item.doc.uri.toString() else selected + item.doc.uri.toString()
                            }.padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(if (item.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null, modifier = Modifier.size(if (item.isDirectory) 54.dp else 38.dp), tint = Color(0xFF78AEF5))
                                Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodyMedium, color = Color(0xFF30343B))
                                if (!item.isDirectory) {
                                    Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall)
                                    IconButton(onClick = { onPreview(item) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.PlayArrow, "Open preview") }; IconButton(onClick = { onManage(item) }, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.MoreVert, "Rename or delete") }
                                }
                            }
                        }
                    }
                }
            } else {
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    items(visible, key = { it.doc.uri.toString() }) { item ->
                        val checked = item.doc.uri.toString() in selected
                        Row(Modifier.fillMaxWidth().clickable {
                            if (item.isDirectory) onOpen(item.doc) else selected = if (checked) selected - item.doc.uri.toString() else selected + item.doc.uri.toString()
                        }.padding(7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (item.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) { Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis); if (!item.isDirectory) Text(formatBytes(item.size), style = MaterialTheme.typography.labelSmall) }
                            if (!item.isDirectory) {
                                IconButton(onClick = { onPreview(item) }) { Icon(Icons.Default.PlayCircle, "Open inside app") }
                                Checkbox(checked, { selected = if (it) selected + item.doc.uri.toString() else selected - item.doc.uri.toString() })
                            }
                            IconButton(onClick = { onManage(item) }) { Icon(Icons.Default.MoreVert, "Rename or delete") }
                        }
                        HorizontalDivider()
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { onCopy(selectedFiles.map { it.doc.uri }) }, enabled = selectedFiles.isNotEmpty(), modifier = Modifier.weight(1f)) { Icon(Icons.Default.ContentCopy, null); Text("Copy") }
                OutlinedButton(onClick = { onCut(selectedFiles.map { it.doc.uri }) }, enabled = selectedFiles.isNotEmpty(), modifier = Modifier.weight(1f)) { Icon(Icons.Default.ContentCut, null); Text("Cut") }
                if (which == Pane.PHONE) Text(formatBytes(pane.items.filter { it.doc.uri.toString() in selected }.sumOf { it.size }), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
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
