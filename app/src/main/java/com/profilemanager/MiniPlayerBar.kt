package com.profilemanager

import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Build
import android.provider.MediaStore
import android.util.Size
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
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
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import coil.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Slim bar shown above the file manager while music/video is loaded in the
 * shared PlaybackService, so leaving the player screen never loses playback.
 * Tap to reopen the full player; X stops and clears the queue.
 */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun MiniPlayerBar(
    onOpen: (android.net.Uri, String, Boolean) -> Unit
) {
    val context = LocalContext.current
    val sessionToken = remember(context) {
        SessionToken(context, ComponentName(context, PlaybackService::class.java))
    }
    var controller by remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(sessionToken) {
        val future = MediaController.Builder(context, sessionToken).buildAsync()
        future.addListener(
            { controller = runCatching { future.get() }.getOrNull() },
            MoreExecutors.directExecutor()
        )
        onDispose {
            MediaController.releaseFuture(future)
            controller = null
        }
    }

    var title by remember { mutableStateOf<String?>(null) }
    var artist by remember { mutableStateOf<String?>(null) }
    var isPlaying by remember { mutableStateOf(false) }
    var isVideo by remember { mutableStateOf(false) }
    var currentUri by remember { mutableStateOf<android.net.Uri?>(null) }
    var progress by remember { mutableFloatStateOf(0f) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isBuffering by remember { mutableStateOf(false) }
    var hasNext by remember { mutableStateOf(false) }
    var hasPrevious by remember { mutableStateOf(false) }
    var artworkData by remember { mutableStateOf<ByteArray?>(null) }

    LaunchedEffect(controller) {
        val active = controller ?: return@LaunchedEffect
        while (true) {
            val item = active.currentMediaItem
            currentUri = item?.localConfiguration?.uri
            title = item?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
            artist = item?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() }
            isVideo = item?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_VIDEO
            isPlaying = active.isPlaying
            isBuffering = active.playbackState == Player.STATE_BUFFERING
            hasNext = active.hasNextMediaItem()
            hasPrevious = active.hasPreviousMediaItem()
            val newArtwork = item?.mediaMetadata?.artworkData
            // Only swap the byte array when its content really changed (a
            // same-size cover for the next track must not stay stale), so
            // the artwork decode below does not rerun every poll.
            if (!java.util.Arrays.equals(newArtwork, artworkData)) artworkData = newArtwork
            durationMs = active.duration.coerceAtLeast(0L)
            positionMs = active.currentPosition.coerceAtLeast(0L)
            progress = if (durationMs > 0L) {
                (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
            delay(500)
        }
    }

    val uri = currentUri
    // Keep the bar (and its controls) visible even when metadata has no title.
    val shownTitle = title ?: "ဖွင့်နေသည် • Now playing"

    // Real artwork: embedded cover from the session metadata first, then a
    // video frame / MediaStore album art. Falls back to the kind icon.
    var artworkBitmap by remember(uri, artworkData) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri, artworkData) {
        artworkBitmap = null
        if (uri != null) artworkBitmap = withContext(Dispatchers.IO) {
            runCatching {
                val bytes = artworkData
                when {
                    bytes != null && bytes.isNotEmpty() ->
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    isVideo && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                        context.contentResolver.loadThumbnail(uri, Size(160, 160), null)
                    isVideo -> {
                        val retriever = MediaMetadataRetriever()
                        try {
                            retriever.setDataSource(context, uri)
                            retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        } finally {
                            retriever.release()
                        }
                    }
                    else -> null
                }
            }.getOrNull()
        }
    }
    var albumArtUri by remember(uri, isVideo) { mutableStateOf<android.net.Uri?>(null) }
    LaunchedEffect(uri, isVideo) {
        albumArtUri = null
        if (!isVideo && uri != null) albumArtUri = withContext(Dispatchers.IO) {
            runCatching {
                context.contentResolver.query(
                    uri, arrayOf(MediaStore.Audio.Media.ALBUM_ID), null, null, null
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        cursor.getLong(0).takeIf { it > 0L }?.let { albumId ->
                            android.content.ContentUris.withAppendedId(
                                android.net.Uri.parse("content://media/external/audio/albumart"),
                                albumId
                            )
                        }
                    } else null
                }
            }.getOrNull()
        }
    }

    if (uri == null) return

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shadowElevation = 6.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
            Row(
                Modifier.fillMaxWidth()
                    .clickable { onOpen(uri, shownTitle, isVideo) }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface),
                    contentAlignment = Alignment.Center
                ) {
                    val frame = artworkBitmap
                    when {
                        frame != null && !frame.isRecycled -> Image(
                            bitmap = frame.asImageBitmap(),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        albumArtUri != null -> AsyncImage(
                            model = albumArtUri,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        else -> Icon(
                            if (isVideo) Icons.Default.Movie else Icons.Default.MusicNote,
                            null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                    if (isBuffering) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(22.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        shownTitle,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        (artist ?: if (isVideo) "ဗီဒီယို • Video" else "သီချင်း • Music") +
                            if (durationMs > 0L)
                                " • " + miniClock(positionMs) + " / " + miniClock(durationMs)
                            else "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { controller?.seekToPreviousMediaItem() }, enabled = hasPrevious) {
                    Icon(Icons.Default.SkipPrevious, "အရင် • Previous")
                }
                FilledIconButton(onClick = {
                    controller?.let { c ->
                        when {
                            c.isPlaying -> c.pause()
                            c.playbackState == Player.STATE_ENDED -> {
                                c.seekTo(c.currentMediaItemIndex.coerceAtLeast(0), 0L)
                                c.prepare()
                                c.play()
                            }
                            else -> c.play()
                        }
                    }
                }) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (isPlaying) "ခဏရပ် • Pause" else "ဖွင့် • Play",
                        modifier = Modifier.size(26.dp)
                    )
                }
                IconButton(onClick = { controller?.seekToNextMediaItem() }, enabled = hasNext) {
                    Icon(Icons.Default.SkipNext, "နောက် • Next")
                }
                IconButton(onClick = {
                    // Explicit stop: forget the resume point for this item.
                    uri.let { stopped ->
                        context.getSharedPreferences("media_resume", android.content.Context.MODE_PRIVATE)
                            .edit().remove("position:" + stopped.toString()).apply()
                    }
                    PlaybackService.clearSleepTimer()
                    controller?.let {
                        it.stop()
                        it.clearMediaItems()
                    }
                    currentUri = null
                    title = null
                    artist = null
                    artworkData = null
                    progress = 0f
                }) {
                    Icon(Icons.Default.Close, "ရပ်ရန် • Stop playback")
                }
            }
        }
    }
}

private fun miniClock(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) "%d:%02d:%02d".format(hours, minutes, seconds)
    else "%d:%02d".format(minutes, seconds)
}
