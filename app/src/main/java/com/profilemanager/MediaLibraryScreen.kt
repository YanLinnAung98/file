package com.profilemanager

import android.content.ContentUris
import android.provider.MediaStore
import android.os.Environment
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import coil.compose.AsyncImage
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
    val albumArtUri: android.net.Uri? = null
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

@Composable
internal fun MediaLibraryScreen(
    mediaType: MediaLibraryType,
    modifier: Modifier = Modifier,
    onOpen: (MediaLibraryEntry) -> Unit,
    onRequestAccess: () -> Unit
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var query by remember(mediaType) { mutableStateOf("") }
    var sortNewest by remember(mediaType) { mutableStateOf(true) }
    var libraryTab by remember(mediaType) { mutableStateOf("All Videos") }
    var favoriteUris by remember(mediaType) { mutableStateOf(context.getSharedPreferences("video_library", android.content.Context.MODE_PRIVATE).getStringSet("favorites", emptySet())?.toSet() ?: emptySet()) }
    var refreshKey by remember(mediaType) { mutableIntStateOf(0) }
    var hasAccess by remember {
        mutableStateOf(
            android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R || Environment.isExternalStorageManager()
        )
    }
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                hasAccess = android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.R ||
                    Environment.isExternalStorageManager()
                refreshKey++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    var entries by remember(mediaType) { mutableStateOf<List<MediaLibraryEntry>>(emptyList()) }
    LaunchedEffect(mediaType, refreshKey, hasAccess) {
        entries = emptyList()
        if (hasAccess) {
            entries = withContext(Dispatchers.IO) {
                runCatching {
                val collection = if (mediaType == MediaLibraryType.VIDEO)
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
                val projection = arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED,
                    MediaStore.MediaColumns.MIME_TYPE,
                    if (mediaType == MediaLibraryType.VIDEO) MediaStore.Video.Media.DURATION else MediaStore.Audio.Media.DURATION
                ) + if (mediaType == MediaLibraryType.AUDIO) arrayOf(
                    MediaStore.Audio.Media.ARTIST,
                    MediaStore.Audio.Media.ALBUM,
                    MediaStore.Audio.Media.ALBUM_ID
                ) else emptyArray()
                val selection = if (mediaType == MediaLibraryType.AUDIO) "${MediaStore.Audio.Media.IS_MUSIC} != 0" else null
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
                        if (mediaType == MediaLibraryType.VIDEO) MediaStore.Video.Media.DURATION else MediaStore.Audio.Media.DURATION
                    )
                    val artistCol = if (mediaType == MediaLibraryType.AUDIO) cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST) else -1
                    val albumCol = if (mediaType == MediaLibraryType.AUDIO) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM) else -1
                    val albumIdCol = if (mediaType == MediaLibraryType.AUDIO) cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID) else -1
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(idCol)
                        val contentUri = ContentUris.withAppendedId(collection, id)
                        result += MediaLibraryEntry(
                            contentUri,
                            cursor.getString(nameCol) ?: "Untitled",
                            cursor.getLong(sizeCol).coerceAtLeast(0L),
                            cursor.getLong(durationCol).coerceAtLeast(0L),
                            cursor.getLong(dateCol).coerceAtLeast(0L) * 1000L,
                            cursor.getString(mimeCol),
                            if (artistCol >= 0) cursor.getString(artistCol)?.takeUnless { it == MediaStore.UNKNOWN_STRING } else null,
                            if (albumCol >= 0) cursor.getString(albumCol)?.takeUnless { it == MediaStore.UNKNOWN_STRING } else null,
                            if (albumIdCol >= 0) cursor.getLong(albumIdCol).takeIf { it > 0L }?.let {
                                ContentUris.withAppendedId("content://media/external/audio/albumart".toUri(), it)
                            } else null
                        )
                    }
                }
                result
            }.getOrDefault(emptyList())
            }
        }
    }
    val visible = remember(entries, query, sortNewest, libraryTab, favoriteUris) {
        entries.filter { entry ->
            val queryMatch = entry.name.contains(query, true) || entry.artist?.contains(query, true) == true || entry.album?.contains(query, true) == true
            val tabMatch = when (libraryTab) {
                "Recent" -> entry.modified >= System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
                "Favorites" -> entry.uri.toString() in favoriteUris
                else -> true
            }
            queryMatch && tabMatch
        }.let { list -> if (sortNewest) list.sortedByDescending { it.modified } else list.sortedBy { it.name.lowercase() } }
    }
    Column(modifier.background(MaterialTheme.colorScheme.background)) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(26.dp),
                color = Color.Transparent
            ) {
                Box(Modifier.background(
                    Brush.linearGradient(
                        if (mediaType == MediaLibraryType.VIDEO)
                            listOf(Color(0xFF172554), Color(0xFF1D4ED8), Color(0xFF0891B2))
                        else listOf(Color(0xFF312E81), Color(0xFF6D28D9), Color(0xFFBE185D))
                    )
                ).padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                            Text(if (mediaType == MediaLibraryType.VIDEO) "YOUR VIDEO SPACE" else "YOUR MUSIC SPACE", color = Color.White.copy(alpha = .76f), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                            Text(if (mediaType == MediaLibraryType.VIDEO) "Video Library" else "Music Library", color = Color.White, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                            Text(if (mediaType == MediaLibraryType.VIDEO) "All your videos, ready to play." else "Your music collection, beautifully organised.", color = Color.White.copy(alpha = .88f), style = MaterialTheme.typography.bodySmall)
                            Surface(color = Color.White.copy(alpha = .16f), shape = RoundedCornerShape(50)) {
                                Text("${entries.size} ${if (mediaType == MediaLibraryType.VIDEO) "videos" else "tracks"}", color = Color.White, modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                        Icon(if (mediaType == MediaLibraryType.VIDEO) Icons.Default.PlayCircleFilled else Icons.Default.LibraryMusic, null, tint = Color.White.copy(alpha = .92f), modifier = Modifier.size(62.dp))
                    }
                }
            }
            if (mediaType == MediaLibraryType.VIDEO) {
                Row(Modifier.fillMaxWidth().horizontalScroll(androidx.compose.foundation.rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("All Videos", "Folders", "Recent", "Favorites").forEach { tab ->
                        FilterChip(selected = libraryTab == tab, onClick = { libraryTab = tab }, label = { Text(tab) })
                    }
                }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(if (mediaType == MediaLibraryType.VIDEO) "Search videos" else "Search songs, artists or albums") },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { query = "" }) { Icon(Icons.Default.Close, "Clear search") } },
                shape = RoundedCornerShape(16.dp)
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(if (mediaType == MediaLibraryType.VIDEO) "All Videos" else "All Songs", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${visible.size} items", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                TextButton(onClick = { sortNewest = !sortNewest }) {
                    Icon(Icons.Default.Sort, null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (sortNewest) "Recently added" else "Name")
                }
                IconButton(onClick = { refreshKey++ }) { Icon(Icons.Default.Refresh, "Refresh library") }
            }
        }
        if (!hasAccess) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Default.FolderOff, null, modifier = Modifier.size(54.dp), tint = MaterialTheme.colorScheme.primary)
                    Text("Allow storage access", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("Grant access to local media so Pro File Manager can build your video and music library.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Button(onClick = onRequestAccess) { Text("Grant access") }
                }
            }
        } else if (visible.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Icon(if (mediaType == MediaLibraryType.VIDEO) Icons.Default.VideoLibrary else Icons.Default.MusicOff, null, modifier = Modifier.size(54.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(if (query.isBlank()) "No media found" else "No matching files", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    Text(if (query.isBlank()) "Add media to your device or refresh the library." else "Try another search.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (query.isNotBlank()) TextButton(onClick = { query = "" }) { Text("Clear search") }
                }
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 14.dp, end = 14.dp, bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(visible, key = { it.uri.toString() }) { entry ->
                    ElevatedCard(
                        modifier = Modifier.fillMaxWidth().clickable { onOpen(entry) },
                        shape = RoundedCornerShape(17.dp)
                    ) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (mediaType == MediaLibraryType.VIDEO) {
                                AsyncImage(
                                    model = entry.uri,
                                    contentDescription = entry.name,
                                    modifier = Modifier.size(width = 104.dp, height = 68.dp).clip(RoundedCornerShape(11.dp)),
                                    contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                )
                            } else {
                                Box(Modifier.size(68.dp).clip(RoundedCornerShape(13.dp)).background(
                                    Brush.linearGradient(listOf(Color(0xFF312E81), Color(0xFF9333EA)))
                                ), contentAlignment = Alignment.Center) {
                                    if (entry.albumArtUri != null) {
                                        AsyncImage(
                                            model = entry.albumArtUri,
                                            contentDescription = "Album artwork for ${entry.album ?: entry.name}",
                                            modifier = Modifier.fillMaxSize(),
                                            contentScale = androidx.compose.ui.layout.ContentScale.Crop
                                        )
                                    } else {
                                        Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(32.dp))
                                    }
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (mediaType == MediaLibraryType.AUDIO && (entry.artist != null || entry.album != null)) {
                                    Text(
                                        listOfNotNull(entry.artist, entry.album).joinToString(" • "),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Text(
                                    "${if (entry.durationMs > 0) libraryMediaClock(entry.durationMs) else "Unknown duration"} • ${libraryFormatBytes(entry.size)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (entry.modified > 0L) Text(
                                    DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(entry.modified)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (mediaType == MediaLibraryType.VIDEO) {
                                IconButton(onClick = {
                                    val updated = favoriteUris.toMutableSet()
                                    if (!updated.add(entry.uri.toString())) updated.remove(entry.uri.toString())
                                    favoriteUris = updated
                                    context.getSharedPreferences("video_library", android.content.Context.MODE_PRIVATE)
                                        .edit().putStringSet("favorites", updated).apply()
                                }) {
                                    Icon(
                                        if (entry.uri.toString() in favoriteUris) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        "Toggle favorite",
                                        tint = if (entry.uri.toString() in favoriteUris) Color(0xFFEF4444) else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                Icon(Icons.Default.PlayCircle, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}
