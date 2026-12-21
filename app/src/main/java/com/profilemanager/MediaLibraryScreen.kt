package com.profilemanager

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

internal enum class MediaLibraryType { VIDEO, AUDIO }

internal data class MediaLibraryEntry(
    val uri: android.net.Uri,
    val name: String,
    val size: Long,
    val durationMs: Long,
    val modified: Long,
    val mime: String?,
    val artist: String? = null,
    val album: String? = null,
    val albumArtUri: android.net.Uri? = null,
    val folder: String? = null
)

private fun libraryMediaClock(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) "%d:%02d:%02d".format(hours, minutes, seconds) else "%d:%02d".format(minutes, seconds)
}

private fun libraryFormatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024.0 && index < units.lastIndex)
    return "%.1f %s".format(value, units[index])
}

/**
 * Real video thumbnail. Coil's core decoder cannot decode video frames, which
 * is why the list used to show blank boxes. MediaStore thumbnails are fast and
 * cached by the system; fall back to a retriever frame on older Android.
 */
@Composable
private fun VideoThumbnail(entry: MediaLibraryEntry, modifier: Modifier) {
    val context = LocalContext.current
    var bitmap by remember(entry.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(entry.uri) {
        bitmap = withContext(Dispatchers.IO) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    context.contentResolver.loadThumbnail(entry.uri, Size(384, 216), null)
                } else {
                    val retriever = MediaMetadataRetriever()
                    try {
                        retriever.setDataSource(context, entry.uri)
                        retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                    } finally {
                        retriever.release()
                    }
                }
            }.getOrNull()
        }
    }
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        val frame = bitmap
        if (frame != null && !frame.isRecycled) {
            Image(
                bitmap = frame.asImageBitmap(),
                contentDescription = entry.name,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            Icon(
                Icons.Default.PlayCircleFilled, null,
                tint = androidx.compose.ui.graphics.Color.White.copy(alpha = 0.85f),
                modifier = Modifier.size(30.dp)
            )
        } else {
            Icon(
                Icons.Default.Movie, null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(30.dp)
            )
        }
    }
}

@Composable
private fun AlbumArtwork(entry: MediaLibraryEntry, modifier: Modifier) {
    Box(
        modifier.background(MaterialTheme.colorScheme.surfaceVariant),
        contentAlignment = Alignment.Center
    ) {
        if (entry.albumArtUri != null) {
            AsyncImage(
                model = entry.albumArtUri,
                contentDescription = "Album artwork for ${entry.album ?: entry.name}",
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                Icons.Default.MusicNote, null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(32.dp)
            )
        }
    }
}

/**
 * Library access is granted by all-files access OR the media read
 * permission for this kind (READ_MEDIA_VIDEO/AUDIO on API 33+,
 * READ_EXTERNAL_STORAGE below) — checking only isExternalStorageManager
 * wrongly locked out users who granted the media permission.
 */
private fun hasMediaLibraryAccess(context: Context, isVideo: Boolean): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
        return true
    }
    val permission = when {
        Build.VERSION.SDK_INT >= 33 ->
            if (isVideo) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_MEDIA_AUDIO
        else -> Manifest.permission.READ_EXTERNAL_STORAGE
    }
    return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MediaLibraryScreen(
    mediaType: MediaLibraryType,
    modifier: Modifier = Modifier,
    onOpen: (MediaLibraryEntry, List<MediaLibraryEntry>) -> Unit,
    onRequestAccess: () -> Unit,
    // Incremented by the host when the player closes over this screen.
    refreshSignal: Int = 0
) {
    val context = LocalContext.current
    val isVideo = mediaType == MediaLibraryType.VIDEO
    var query by remember(mediaType) { mutableStateOf("") }
    var sortMode by remember(mediaType) { mutableStateOf("Newest") }
    var sortMenu by remember(mediaType) { mutableStateOf(false) }
    var gridMode by remember(mediaType) { mutableStateOf(false) }
    val tabs = if (isVideo) listOf("All", "Folders", "Recent", "Favorites")
    else listOf("All", "Albums", "Artists", "Folders", "Favorites", "Playlists")
    var libraryTab by remember(mediaType) { mutableStateOf("All") }
    var selectedGroup by remember(mediaType) { mutableStateOf<String?>(null) }
    val favoritesPrefsName = if (isVideo) "video_library" else "audio_library"
    var favoriteUris by remember(mediaType) {
        mutableStateOf(
            context.getSharedPreferences(favoritesPrefsName, android.content.Context.MODE_PRIVATE)
                .getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
        )
    }
    // Playlists (audio): name -> ordered track uris, stored as JSON in prefs.
    // Create / add / remove / delete / play are all wired below.
    var playlists by remember(mediaType) {
        mutableStateOf<Map<String, List<String>>>(
            if (isVideo) emptyMap() else runCatching {
                val raw = context.getSharedPreferences("audio_playlists", android.content.Context.MODE_PRIVATE)
                    .getString("playlists_json", null) ?: return@runCatching emptyMap()
                val json = JSONObject(raw)
                val result = LinkedHashMap<String, List<String>>()
                json.keys().forEach { name ->
                    val array = json.optJSONArray(name) ?: JSONArray()
                    result[name] = (0 until array.length()).mapNotNull { array.optString(it).takeIf { uri -> uri.isNotBlank() } }
                }
                result
            }.getOrDefault(emptyMap())
        )
    }
    var selectedPlaylist by remember(mediaType) { mutableStateOf<String?>(null) }
    var showCreatePlaylist by remember(mediaType) { mutableStateOf(false) }
    var deletePlaylistTarget by remember(mediaType) { mutableStateOf<String?>(null) }
    var newPlaylistName by remember(mediaType) { mutableStateOf("") }
    var addToPlaylistEntry by remember(mediaType) { mutableStateOf<MediaLibraryEntry?>(null) }
    fun savePlaylists(updated: Map<String, List<String>>) {
        playlists = updated
        runCatching {
            val json = JSONObject()
            updated.forEach { (name, uris) -> json.put(name, JSONArray(uris)) }
            context.getSharedPreferences("audio_playlists", android.content.Context.MODE_PRIVATE)
                .edit().putString("playlists_json", json.toString()).apply()
        }
    }
    fun createPlaylist(name: String, firstEntry: MediaLibraryEntry? = null) {
        val clean = name.trim()
        if (clean.isBlank() || playlists.containsKey(clean)) return
        savePlaylists(playlists + (clean to listOfNotNull(firstEntry?.uri?.toString())))
    }
    fun addToPlaylist(name: String, entry: MediaLibraryEntry) {
        val current = playlists[name] ?: return
        if (entry.uri.toString() in current) return
        savePlaylists(playlists + (name to current + entry.uri.toString()))
    }
    var refreshKey by remember(mediaType) { mutableIntStateOf(0) }
    var hasAccess by remember(mediaType) {
        mutableStateOf(hasMediaLibraryAccess(context, isVideo))
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasAccess = hasMediaLibraryAccess(context, isVideo)
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // The player writes watch history/resume positions while this screen is
    // covered by its dialog (no ON_RESUME, and this screen stays composed),
    // so the host signals player close and we refresh Recent / Continue
    // Watching. ON_RESUME above covers returning to the app.
    LaunchedEffect(refreshSignal) { if (refreshSignal > 0) refreshKey++ }
    // Favourites are also toggled inside the player while this screen is
    // covered: reload them on every refresh instead of showing (and later
    // overwriting with) a stale set.
    LaunchedEffect(refreshKey, mediaType) {
        favoriteUris = context.getSharedPreferences(favoritesPrefsName, android.content.Context.MODE_PRIVATE)
            .getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
    }

    // Back from a group/playlist returns to its list, not out of the tab.
    BackHandler(enabled = selectedGroup != null || selectedPlaylist != null) {
        if (selectedPlaylist != null) selectedPlaylist = null else selectedGroup = null
    }

    // null = still loading, so the screen never flashes "No media found".
    var entries by remember(mediaType) { mutableStateOf<List<MediaLibraryEntry>?>(null) }
    LaunchedEffect(mediaType, refreshKey, hasAccess) {
        if (!hasAccess) {
            entries = emptyList()
            return@LaunchedEffect
        }
        entries = withContext(Dispatchers.IO) {
            runCatching {
                val collection = if (isVideo)
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.MIME_TYPE,
                    if (isVideo) MediaStore.Video.Media.DURATION else MediaStore.Audio.Media.DURATION,
                    "bucket_display_name"
                ) + if (!isVideo) arrayOf(
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.ALBUM_ID
                ) else emptyArray()
                // All audio (music, podcasts, recordings) except system
                // ringtones / notifications / alarms. IS_MUSIC hid
                // podcasts and voice recordings from the library.
                val selection = if (!isVideo)
                    "${MediaStore.Audio.Media.IS_RINGTONE} = 0 AND " +
                        "${MediaStore.Audio.Media.IS_NOTIFICATION} = 0 AND " +
                        "${MediaStore.Audio.Media.IS_ALARM} = 0"
                else null
                val result = mutableListOf<MediaLibraryEntry>()
                context.contentResolver.query(
                    collection, projection, selection, null,
                    "${MediaStore.MediaColumns.DATE_MODIFIED} DESC"
                )?.use { cursor ->
                    val idCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val dateCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val durationCol = cursor.getColumnIndexOrThrow(
                        if (isVideo) MediaStore.Video.Media.DURATION else MediaStore.Audio.Media.DURATION
                    )
                    val bucketCol = cursor.getColumnIndex("bucket_display_name")
                    val artistCol = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST) else -1
                    val albumCol = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM) else -1
                    val albumIdCol = if (!isVideo) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID) else -1
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        result += MediaLibraryEntry(
                            uri = ContentUris.withAppendedId(collection, id),
                            name = cursor.getString(nameCol) ?: "Untitled",
                            size = cursor.getLong(sizeCol).coerceAtLeast(0L),
                            durationMs = cursor.getLong(durationCol).coerceAtLeast(0L),
                            modified = cursor.getLong(dateCol).coerceAtLeast(0L) * 1000L,
                            mime = cursor.getString(mimeCol),
                            artist = if (artistCol >= 0) cursor.getString(artistCol)
                                ?.takeUnless { it == MediaStore.UNKNOWN_STRING || it.isBlank() } else null,
                            album = if (albumCol >= 0) cursor.getString(albumCol)
                                ?.takeUnless { it == MediaStore.UNKNOWN_STRING || it.isBlank() } else null,
                            albumArtUri = if (albumIdCol >= 0) cursor.getLong(albumIdCol).takeIf { it > 0L }?.let {
                                ContentUris.withAppendedId("content://media/external/audio/albumart".toUri(), it)
                            } else null,
                            folder = if (bucketCol >= 0) cursor.getString(bucketCol)?.takeIf { it.isNotBlank() } else null
                        )
                    }
                }
                result
            }.getOrDefault(emptyList())
        }
    }

    val allEntries = entries ?: emptyList()
    // Watch/listen history written by the player (uri -> last played time).
    val history = remember(refreshKey, libraryTab) {
        runCatching {
            context.getSharedPreferences("media_history", android.content.Context.MODE_PRIVATE)
                .all.entries.mapNotNull { (key, value) ->
                    if (key.startsWith("watched:") && value is Long) key.removePrefix("watched:") to value else null
                }.toMap()
        }.getOrDefault(emptyMap())
    }
    val resumePositions = remember(refreshKey, libraryTab) {
        runCatching {
            context.getSharedPreferences("media_resume", android.content.Context.MODE_PRIVATE)
                .all.entries.mapNotNull { (key, value) ->
                    if (key.startsWith("position:") && value is Long && value > 0L)
                        key.removePrefix("position:") to value else null
                }.toMap()
        }.getOrDefault(emptyMap())
    }

    fun groupKey(entry: MediaLibraryEntry): String = when (libraryTab) {
        "Albums" -> entry.album ?: "Unknown album"
        "Artists" -> entry.artist ?: "Unknown artist"
        else -> entry.folder ?: "Other"
    }

    val searched = remember(allEntries, query) {
        if (query.isBlank()) allEntries else allEntries.filter { entry ->
            entry.name.contains(query, true) ||
                entry.artist?.contains(query, true) == true ||
                entry.album?.contains(query, true) == true ||
                entry.folder?.contains(query, true) == true
        }
    }
    val isGroupTab = libraryTab in listOf("Folders", "Albums", "Artists")
    val groups = remember(searched, libraryTab) {
        if (!isGroupTab) emptyList<Triple<String, Int, Long>>()
        else searched.groupBy { groupKey(it) }.entries
            .map { Triple(it.key, it.value.size, it.value.sumOf { entry -> entry.durationMs }) }
            .sortedWith(compareByDescending<Triple<String, Int, Long>> { it.second }.thenBy { it.first.lowercase() })
    }
    // Continue watching: real in-progress videos from resume positions,
    // most recently watched first.
    val continueWatching = remember(allEntries, history, resumePositions) {
        if (!isVideo) emptyList()
        else allEntries.filter { entry ->
            val resume = resumePositions[entry.uri.toString()] ?: return@filter false
            entry.durationMs > 0L && resume > 5_000L && resume < entry.durationMs - 5_000L
        }.sortedByDescending { history[it.uri.toString()] ?: 0L }.take(12)
    }
    val visible = remember(searched, sortMode, libraryTab, favoriteUris, selectedGroup, selectedPlaylist, playlists, history) {
        val filtered = when {
            libraryTab == "Recent" -> searched
                .filter { history.containsKey(it.uri.toString()) }
                .sortedByDescending { history[it.uri.toString()] ?: 0L }
            libraryTab == "Favorites" -> searched.filter { it.uri.toString() in favoriteUris }
            libraryTab == "Playlists" && selectedPlaylist != null -> {
                val order = playlists[selectedPlaylist ?: ""].orEmpty()
                searched.filter { it.uri.toString() in order }
                    .sortedBy { order.indexOf(it.uri.toString()) }
            }
            libraryTab == "Playlists" -> emptyList()
            isGroupTab && selectedGroup != null -> searched.filter { groupKey(it) == selectedGroup }
            else -> searched
        }
        // Recent keeps watch order; a playlist keeps its own track order.
        if (libraryTab == "Recent" || libraryTab == "Playlists") filtered
        else when (sortMode) {
            "Name" -> filtered.sortedBy { it.name.lowercase() }
            "Oldest" -> filtered.sortedBy { it.modified }
            "Duration" -> filtered.sortedByDescending { it.durationMs }
            "Size" -> filtered.sortedByDescending { it.size }
            else -> filtered.sortedByDescending { it.modified }
        }
    }
    fun tabCount(tab: String): Int = when (tab) {
        "All" -> allEntries.size
        "Recent" -> allEntries.count { history.containsKey(it.uri.toString()) }
        "Favorites" -> allEntries.count { it.uri.toString() in favoriteUris }
        "Folders" -> allEntries.map { it.folder ?: "Other" }.distinct().size
        "Albums" -> allEntries.map { it.album ?: "Unknown album" }.distinct().size
        "Artists" -> allEntries.map { it.artist ?: "Unknown artist" }.distinct().size
        "Playlists" -> playlists.size
        else -> 0
    }

    fun toggleFavorite(entry: MediaLibraryEntry) {
        // Start from the stored set so a change made in the player is
        // never overwritten by stale in-memory state.
        val stored = context.getSharedPreferences(favoritesPrefsName, android.content.Context.MODE_PRIVATE)
            .getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
        val updated = stored.toMutableSet()
        if (!updated.add(entry.uri.toString())) updated.remove(entry.uri.toString())
        favoriteUris = updated
        context.getSharedPreferences(favoritesPrefsName, android.content.Context.MODE_PRIVATE)
            .edit().putStringSet("favorites", updated).apply()
    }

    Column(modifier.background(MaterialTheme.colorScheme.background)) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant
            ) {
                Row(
                    Modifier.padding(horizontal = 18.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            if (isVideo) "ဗီဒီယို • Video Library" else "သီချင်း • Music Library",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            when {
                                entries == null -> "ဖွင့်နေသည်… Loading…"
                                isVideo -> "${allEntries.size} ဗီဒီယို • ${libraryMediaClock(allEntries.sumOf { it.durationMs })}"
                                else -> "${allEntries.size} သီချင်း • ${libraryMediaClock(allEntries.sumOf { it.durationMs })}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Icon(
                        if (isVideo) Icons.Default.VideoLibrary else Icons.Default.LibraryMusic,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(40.dp)
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                tabs.forEach { tab ->
                    FilterChip(
                        selected = libraryTab == tab,
                        onClick = { libraryTab = tab; selectedGroup = null; selectedPlaylist = null },
                        label = { Text(
                            (when (tab) {
                                "All" -> "အားလုံး"
                                "Folders" -> "ဖိုင်တွဲ"
                                "Recent" -> "မကြာသေး"
                                "Favorites" -> "အကြိုက်ဆုံး"
                                "Albums" -> "အယ်လ်ဘမ်"
                                "Artists" -> "အဆိုတော်"
                                "Playlists" -> "သီချင်းစာရင်း"
                                else -> tab
                            }) + " (" + tabCount(tab) + ")"
                        ) }
                    )
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(if (isVideo) "ဗီဒီယို ရှာ • Search videos" else "သီချင်း ရှာ • Search songs") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Close, "ရှင်း • Clear search")
                    }
                },
                shape = RoundedCornerShape(16.dp)
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    when {
                        isGroupTab && selectedGroup == null -> "${groups.size} ခု"
                        libraryTab == "Playlists" && selectedPlaylist == null -> "${playlists.size} စာရင်း • playlists"
                        selectedPlaylist != null -> "$selectedPlaylist • ${visible.size} သီချင်း"
                        selectedGroup != null -> "$selectedGroup • ${visible.size} ခု"
                        else -> "${visible.size} ခု • items"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                // Sort does not apply to Recent (watch order), Playlists
                // (own track order) or a group list (grouped order);
                // grid does not apply to group/playlist lists.
                val showSort = libraryTab != "Recent" && libraryTab != "Playlists" &&
                    !(isGroupTab && selectedGroup == null)
                val showGrid = !(isGroupTab && selectedGroup == null) &&
                    !(libraryTab == "Playlists" && selectedPlaylist == null)
                if (showSort) Box {
                    TextButton(onClick = { sortMenu = true }) {
                        Icon(Icons.Default.Sort, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when (sortMode) {
                                "Newest" -> "အသစ်ဆုံး"
                                "Oldest" -> "အဟောင်းဆုံး"
                                "Name" -> "အမည်"
                                "Duration" -> "အရှည်ဆုံး"
                                "Size" -> "အကြီးဆုံး"
                                else -> sortMode
                            }
                        )
                    }
                    DropdownMenu(expanded = sortMenu, onDismissRequest = { sortMenu = false }) {
                        listOf("Newest", "Oldest", "Name", "Duration", "Size").forEach { mode ->
                            DropdownMenuItem(
                                text = { Text(when (mode) {
                                "Newest" -> "အသစ်ဆုံး • Newest"
                                "Oldest" -> "အဟောင်းဆုံး • Oldest"
                                "Name" -> "အမည် • Name"
                                "Duration" -> "အရှည်ဆုံး • Longest first"
                                "Size" -> "အကြီးဆုံး • Largest first"
                                else -> mode
                            }) },
                                leadingIcon = { if (sortMode == mode) Icon(Icons.Default.Check, null) },
                                onClick = { sortMode = mode; sortMenu = false }
                            )
                        }
                    }
                }
                if (showGrid) IconButton(onClick = { gridMode = !gridMode }) {
                    Icon(
                        if (gridMode) Icons.Default.ViewList else Icons.Default.GridView,
                        if (gridMode) "စာရင်း • List view" else "ကွက် • Grid view"
                    )
                }
                IconButton(onClick = { refreshKey++ }) { Icon(Icons.Default.Refresh, "ပြန်ဖတ် • Refresh") }
            }
            if (isGroupTab && selectedGroup != null) {
                TextButton(onClick = { selectedGroup = null }) {
                    Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("အားလုံး • All")
                }
            }
            if (libraryTab == "Playlists" && selectedPlaylist == null) {
                Button(onClick = { newPlaylistName = ""; showCreatePlaylist = true }) {
                    Icon(Icons.Default.PlaylistAdd, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("စာရင်းအသစ် • New playlist")
                }
            }
            if (libraryTab == "Playlists" && selectedPlaylist != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { selectedPlaylist = null }) {
                        Icon(Icons.Default.ArrowBack, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("စာရင်းအားလုံး • All playlists")
                    }
                    Spacer(Modifier.weight(1f))
                    Button(
                        onClick = { visible.firstOrNull()?.let { onOpen(it, visible) } },
                        enabled = visible.isNotEmpty()
                    ) {
                        Icon(Icons.Default.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("အားလုံး ဖွင့် • Play all")
                    }
                }
            }
            if (isVideo && libraryTab == "All" && query.isBlank() && continueWatching.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("ဆက်ကြည့်ရန် • Continue watching", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(continueWatching, key = { "cw-" + it.uri.toString() }) { entry ->
                            val resume = resumePositions[entry.uri.toString()] ?: 0L
                            ElevatedCard(
                                modifier = Modifier.width(184.dp).clickable { onOpen(entry, continueWatching) },
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Column {
                                    VideoThumbnail(entry, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                                    LinearProgressIndicator(
                                        progress = {
                                            if (entry.durationMs > 0L)
                                                (resume.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f)
                                            else 0f
                                        },
                                        modifier = Modifier.fillMaxWidth().height(3.dp)
                                    )
                                    Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(entry.name, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            libraryMediaClock((entry.durationMs - resume).coerceAtLeast(0L)) + " ကျန် • ဆက် " + libraryMediaClock(resume),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (showCreatePlaylist) {
            AlertDialog(
                onDismissRequest = { showCreatePlaylist = false },
                title = { Text("စာရင်းအသစ် • New playlist") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = newPlaylistName, onValueChange = { newPlaylistName = it },
                            singleLine = true, label = { Text("စာရင်း အမည် • Playlist name") }
                        )
                        if (newPlaylistName.trim().isNotBlank() && playlists.containsKey(newPlaylistName.trim())) {
                            Text("ဒီအမည် ရှိပြီးသား • Name already exists.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = newPlaylistName.trim().isNotBlank() && !playlists.containsKey(newPlaylistName.trim()),
                        onClick = { createPlaylist(newPlaylistName); showCreatePlaylist = false }
                    ) { Text("ဖန်တီး • Create") }
                },
                dismissButton = { TextButton(onClick = { showCreatePlaylist = false }) { Text("မလုပ် • Cancel") } }
            )
        }
        deletePlaylistTarget?.let { name ->
            AlertDialog(
                onDismissRequest = { deletePlaylistTarget = null },
                title = { Text("စာရင်း ဖျက်မလား • Delete playlist?") },
                text = {
                    Text(
                        "\"$name\" ကို ဖျက်မည်။ သီချင်းများ ကျန်ရစ်မည်။ • Songs stay in your library.",
                        maxLines = 3, overflow = TextOverflow.Ellipsis
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        savePlaylists(playlists - name)
                        if (selectedPlaylist == name) selectedPlaylist = null
                        deletePlaylistTarget = null
                    }) { Text("ဖျက် • Delete", color = MaterialTheme.colorScheme.error) }
                },
                dismissButton = {
                    TextButton(onClick = { deletePlaylistTarget = null }) { Text("မလုပ် • Cancel") }
                }
            )
        }
        addToPlaylistEntry?.let { entry ->
            AlertDialog(
                onDismissRequest = { addToPlaylistEntry = null },
                title = { Text("စာရင်းသို့ ထည့် • Add to playlist") },
                text = {
                    Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                        Text(entry.name.substringBeforeLast("."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(8.dp))
                        if (playlists.isEmpty()) {
                            Text("စာရင်း မရှိသေးပါ • No playlists yet.", style = MaterialTheme.typography.bodySmall)
                        }
                        playlists.forEach { (name, uris) ->
                            val alreadyIn = entry.uri.toString() in uris
                            Row(
                                Modifier.fillMaxWidth().clickable(enabled = !alreadyIn) {
                                    addToPlaylist(name, entry); addToPlaylistEntry = null
                                }.padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.QueueMusic, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (alreadyIn) "ထည့်ပြီးသား • Already added" else "${uris.size} သီချင်း",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (alreadyIn) Icon(Icons.Default.Check, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = newPlaylistName, onValueChange = { newPlaylistName = it },
                            singleLine = true, label = { Text("စာရင်းအသစ် အမည် • New playlist name") },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = newPlaylistName.trim().isNotBlank() && !playlists.containsKey(newPlaylistName.trim()),
                        onClick = {
                            createPlaylist(newPlaylistName, entry)
                            newPlaylistName = ""
                            addToPlaylistEntry = null
                        }
                    ) { Text("ဖန်တီး၍ ထည့် • Create & add") }
                },
                dismissButton = { TextButton(onClick = { addToPlaylistEntry = null }) { Text("မလုပ် • Cancel") } }
            )
        }

        when {
            !hasAccess -> {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Icon(Icons.Default.FolderOff, null, modifier = Modifier.size(54.dp), tint = MaterialTheme.colorScheme.primary)
                        Text("ခွင့်ပြုချက် ပေးပါ • Allow access", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                        Text(
                            "ဗီဒီယို/သီချင်း စာရင်း ပြရန် ခွင့်ပြုချက် လိုပါသည်။ • Grant access to local media for your library.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Button(onClick = onRequestAccess) { Text("ခွင့်ပြု • Grant access") }
                    }
                }
            }
            entries == null -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            libraryTab == "Playlists" && selectedPlaylist == null -> {
                val shownPlaylists = if (query.isBlank()) playlists.entries.toList()
                    else playlists.entries.filter { it.key.contains(query, true) }
                if (shownPlaylists.isEmpty()) {
                    EmptyLibrary(isVideo, query, libraryTab) { query = "" }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(shownPlaylists, key = { it.key }) { (name, uris) ->
                            val songs = uris.mapNotNull { uri -> allEntries.firstOrNull { it.uri.toString() == uri } }
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth().clickable { selectedPlaylist = name },
                                shape = RoundedCornerShape(17.dp)
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val first = songs.firstOrNull()
                                    if (first != null) {
                                        AlbumArtwork(first, Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)))
                                    } else {
                                        Box(
                                            Modifier.size(54.dp).clip(RoundedCornerShape(10.dp))
                                                .background(MaterialTheme.colorScheme.surfaceVariant),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Icon(Icons.Default.QueueMusic, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                                        }
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            "${songs.size} သီချင်း" +
                                                if (songs.isNotEmpty()) " • " + libraryMediaClock(songs.sumOf { it.durationMs }) else " • သီချင်း ထည့်ပါ",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    IconButton(onClick = { deletePlaylistTarget = name }) {
                                        Icon(Icons.Default.Delete, "စာရင်း ဖျက် • Delete playlist", tint = MaterialTheme.colorScheme.error)
                                    }
                                    Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            isGroupTab && selectedGroup == null -> {
                if (groups.isEmpty()) {
                    EmptyLibrary(isVideo, query) { query = "" }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 22.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(groups, key = { it.first }) { (name, count, totalDuration) ->
                            ElevatedCard(
                                modifier = Modifier.fillMaxWidth().clickable { selectedGroup = name },
                                shape = RoundedCornerShape(17.dp)
                            ) {
                                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                    val representative = searched.firstOrNull { groupKey(it) == name }
                                    when {
                                        libraryTab == "Albums" && representative != null ->
                                            AlbumArtwork(representative, Modifier.size(54.dp).clip(RoundedCornerShape(10.dp)))
                                        isVideo && representative != null ->
                                            VideoThumbnail(representative, Modifier.size(width = 76.dp, height = 48.dp).clip(RoundedCornerShape(10.dp)))
                                        else -> Icon(
                                            when (libraryTab) {
                                                "Albums" -> Icons.Default.Album
                                                "Artists" -> Icons.Default.Person
                                                else -> Icons.Default.Folder
                                            },
                                            null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }
                                    Spacer(Modifier.width(12.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text("$count ခု" + if (totalDuration > 0L) " • " + libraryMediaClock(totalDuration) else "", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
            visible.isEmpty() -> {
                EmptyLibrary(isVideo, query, libraryTab) { query = "" }
            }
            gridMode -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(if (isVideo) 2 else 3),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 22.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    gridItems(visible, key = { it.uri.toString() }) { entry ->
                        ElevatedCard(
                            modifier = Modifier.fillMaxWidth().clickable { onOpen(entry, visible) },
                            shape = RoundedCornerShape(15.dp)
                        ) {
                            Column {
                                Box {
                                    if (isVideo) {
                                        VideoThumbnail(entry, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
                                    } else {
                                        AlbumArtwork(entry, Modifier.fillMaxWidth().aspectRatio(1f))
                                    }
                                    IconButton(
                                        onClick = { toggleFavorite(entry) },
                                        modifier = Modifier.align(Alignment.TopEnd)
                                            .background(
                                                MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                                                RoundedCornerShape(bottomStart = 12.dp)
                                            )
                                    ) {
                                        Icon(
                                            if (entry.uri.toString() in favoriteUris) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                            "အကြိုက်ဆုံး • Favorite",
                                            tint = if (entry.uri.toString() in favoriteUris)
                                                MaterialTheme.colorScheme.error
                                            else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    }
                                }
                                val gridResume = resumePositions[entry.uri.toString()]
                                if (gridResume != null && entry.durationMs > 0L && gridResume < entry.durationMs - 5_000L) {
                                    LinearProgressIndicator(
                                        progress = { (gridResume.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(3.dp)
                                    )
                                }
                                Column(Modifier.padding(9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(if (isVideo) entry.name else entry.name.substringBeforeLast("."), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (entry.durationMs > 0) libraryMediaClock(entry.durationMs) else libraryFormatBytes(entry.size),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
            else -> {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(visible, key = { it.uri.toString() }) { entry ->
                        ElevatedCard(
                            modifier = Modifier.fillMaxWidth().clickable { onOpen(entry, visible) },
                            shape = RoundedCornerShape(17.dp)
                        ) {
                            Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isVideo) {
                                    VideoThumbnail(
                                        entry,
                                        Modifier.size(width = 104.dp, height = 62.dp).clip(RoundedCornerShape(11.dp))
                                    )
                                } else {
                                    AlbumArtwork(entry, Modifier.size(62.dp).clip(RoundedCornerShape(11.dp)))
                                }
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(
                                        if (isVideo) entry.name else entry.name.substringBeforeLast("."),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (!isVideo && (entry.artist != null || entry.album != null)) {
                                        Text(
                                            listOfNotNull(entry.artist, entry.album).joinToString(" • "),
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    val resume = resumePositions[entry.uri.toString()]
                                    Text(
                                        buildString {
                                            if (entry.durationMs > 0) append(libraryMediaClock(entry.durationMs))
                                            else append(libraryFormatBytes(entry.size))
                                            if (resume != null && entry.durationMs > 0 && resume < entry.durationMs - 5_000L) {
                                                append(" • ဆက် ")
                                                append(libraryMediaClock(resume))
                                            }
                                        },
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val listResume = resumePositions[entry.uri.toString()]
                                    if (listResume != null && entry.durationMs > 0L && listResume < entry.durationMs - 5_000L) {
                                        LinearProgressIndicator(
                                            progress = { (listResume.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth().height(3.dp)
                                        )
                                    }
                                }
                                if (!isVideo && libraryTab != "Playlists") {
                                    IconButton(onClick = { newPlaylistName = ""; addToPlaylistEntry = entry }) {
                                        Icon(Icons.Default.PlaylistAdd, "စာရင်းသို့ ထည့် • Add to playlist", tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                                if (libraryTab == "Playlists" && selectedPlaylist != null) {
                                    IconButton(onClick = {
                                        val name = selectedPlaylist!!
                                        savePlaylists(playlists + (name to playlists[name].orEmpty().filter { it != entry.uri.toString() }))
                                    }) {
                                        Icon(Icons.Default.Close, "စာရင်းမှ ဖယ် • Remove from playlist", tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                                IconButton(onClick = { toggleFavorite(entry) }) {
                                    Icon(
                                        if (entry.uri.toString() in favoriteUris) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        "အကြိုက်ဆုံး • Favorite",
                                        tint = if (entry.uri.toString() in favoriteUris)
                                            MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun EmptyLibrary(isVideo: Boolean, query: String, tab: String = "All", onClearQuery: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(
                if (isVideo) Icons.Default.VideoLibrary else Icons.Default.MusicOff,
                null,
                modifier = Modifier.size(54.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Text(
                when {
                    query.isNotBlank() -> "မတွေ့ပါ • No matching files"
                    tab == "Recent" -> "မကြည့်ရသေးပါ • Nothing watched yet"
                    tab == "Favorites" -> "အကြိုက်ဆုံး မရှိသေးပါ • No favorites yet"
                    tab == "Playlists" -> "စာရင်း မရှိသေးပါ • No playlists yet"
                    else -> "မတွေ့ပါ • No media found"
                },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                when {
                    query.isNotBlank() -> "အခြား စကားလုံးဖြင့် ရှာကြည့်ပါ။ • Try another search."
                    tab == "Recent" -> "ကြည့်ပြီးသား ဗီဒီယိုများ ဒီမှာ ပေါ်မည်။"
                    tab == "Favorites" -> "နှလုံးပုံ နှိပ်၍ ဒီမှာ သိမ်းပါ။"
                    tab == "Playlists" -> "စာရင်း ဖန်တီးပြီး သီချင်း ထည့်ပါ။"
                    else -> "ဖိုင်ထည့်ပါ သို့မဟုတ် ပြန်ဖတ်ပါ။ • Refresh the library."
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (query.isNotBlank()) TextButton(onClick = onClearQuery) { Text("ရှင်း • Clear search") }
        }
    }
}
