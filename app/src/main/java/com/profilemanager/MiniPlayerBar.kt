package com.profilemanager

import android.content.ComponentName
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import kotlinx.coroutines.delay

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

    LaunchedEffect(controller) {
        val active = controller ?: return@LaunchedEffect
        while (true) {
            val item = active.currentMediaItem
            currentUri = item?.localConfiguration?.uri
            title = item?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() }
            artist = item?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() }
            isVideo = item?.mediaMetadata?.mediaType == MediaMetadata.MEDIA_TYPE_VIDEO
            isPlaying = active.isPlaying
            val duration = active.duration
            progress = if (duration > 0L) {
                (active.currentPosition.toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            } else 0f
            delay(600)
        }
    }

    val uri = currentUri
    val shownTitle = title
    if (uri == null || shownTitle == null) return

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
                Icon(
                    if (isVideo) Icons.Default.Movie else Icons.Default.MusicNote,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(30.dp)
                )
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
                        artist ?: if (isVideo) "Video" else "Music",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { controller?.seekToPreviousMediaItem() }) {
                    Icon(Icons.Default.SkipPrevious, "Previous")
                }
                IconButton(onClick = {
                    controller?.let { if (it.isPlaying) it.pause() else it.play() }
                }) {
                    Icon(
                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        if (isPlaying) "Pause" else "Play",
                        modifier = Modifier.size(30.dp)
                    )
                }
                IconButton(onClick = { controller?.seekToNextMediaItem() }) {
                    Icon(Icons.Default.SkipNext, "Next")
                }
                IconButton(onClick = {
                    controller?.let {
                        it.stop()
                        it.clearMediaItems()
                    }
                    currentUri = null
                    title = null
                }) {
                    Icon(Icons.Default.Close, "Stop playback")
                }
            }
        }
    }
}
