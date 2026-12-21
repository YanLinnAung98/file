package com.profilemanager

import android.annotation.SuppressLint
import android.app.Activity
import android.app.PictureInPictureParams
import android.os.Build
import android.util.Rational
import android.content.Context
import android.content.ContextWrapper
import android.content.ComponentName
import android.media.AudioManager
import android.media.MediaMetadataRetriever
import android.content.ContentValues
import android.provider.MediaStore
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.content.ClipData
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntSize
import android.provider.OpenableColumns
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import androidx.media3.ui.TrackSelectionDialogBuilder
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

private enum class MediaKind { VIDEO, AUDIO, IMAGE, PDF, TEXT, ARCHIVE, OTHER }

private data class AudioTrackMetadata(val uri: android.net.Uri, val title: String?, val artist: String?, val album: String?, val artwork: Bitmap?, val artworkBytes: ByteArray?)

private fun decodeAlbumArtwork(bytes: ByteArray): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

    var sampleSize = 1
    while (bounds.outWidth / sampleSize > 512 || bounds.outHeight / sampleSize > 512) {
        sampleSize *= 2
    }
    return BitmapFactory.decodeByteArray(
        bytes,
        0,
        bytes.size,
        BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.RGB_565
        }
    )
}

private fun mediaKind(name: String, mime: String?): MediaKind {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when {
        // Editable text first (extension wins over MIME, so ".ts" is
        // TypeScript here, never video/mp2t). MainActivity routes these to
        // the text editor before MediaCenter; this keeps any direct call
        // consistent instead of double-opening in two viewers.
        isEditableTextFile(name, mime) -> MediaKind.TEXT
        mime?.startsWith("video/") == true || ext in setOf("mp4","m4v","mov","3gp","webm","mkv","mpeg","mpg","avi","flv","wmv") -> MediaKind.VIDEO
        mime?.startsWith("audio/") == true || ext in setOf("mp3","m4a","aac","ogg","opus","wav","flac","amr","mid","midi","wma") -> MediaKind.AUDIO
        mime?.startsWith("image/") == true || ext in setOf("jpg","jpeg","png","webp","gif","bmp","heic","heif","avif","svg","tif","tiff") -> MediaKind.IMAGE
        mime == "application/pdf" || ext == "pdf" -> MediaKind.PDF
        ext in setOf("zip","cbz") -> MediaKind.ARCHIVE
        else -> MediaKind.OTHER
    }
}

/** PDF viewer states: loading is distinct from failure (no error flash). */
private sealed interface PdfViewerState {
    data object Loading : PdfViewerState
    data class Ready(val bitmap: Bitmap, val pageCount: Int, val page: Int) : PdfViewerState
    data class Failed(val message: String) : PdfViewerState
}

private data class ArchiveEntryInfo(val name: String, val isDirectory: Boolean, val size: Long)

private sealed interface ArchiveViewerState {
    data object Loading : ArchiveViewerState
    data class Ready(
        val entries: List<ArchiveEntryInfo>,
        val truncated: Boolean,
        val totalBytes: Long,
        val knownSizes: Int
    ) : ArchiveViewerState
    data class Failed(val message: String) : ArchiveViewerState
}

/** Share one file through the system chooser; failure is a toast, not a crash. */
private fun shareViewerFile(context: Context, uri: android.net.Uri, name: String, mime: String?) {
    runCatching {
        val share = Intent(Intent.ACTION_SEND).apply {
            type = mime ?: "*/*"
            putExtra(Intent.EXTRA_STREAM, uri)
            clipData = ClipData.newUri(context.contentResolver, name, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(share, "Share $name"))
    }.onFailure {
        android.widget.Toast.makeText(
            context, "Share failed: ${it.message ?: "no app can receive this file"}",
            android.widget.Toast.LENGTH_LONG
        ).show()
    }
}

/**
 * Clamp a zoom pan offset so the content can never be dragged off-screen
 * and lost: at scale 1 the offset is always 0, and it grows only with the
 * amount the scaled content overflows the container.
 */
private fun clampViewerOffset(offset: Float, scale: Float, containerPx: Int): Float {
    if (scale <= 1f || containerPx <= 0) return 0f
    val max = containerPx * (scale - 1f) / 2f
    return offset.coerceIn(-max, max)
}

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

// One dark theme for the whole player, matching the file manager's dark
// scheme, so dialogs/menus never fall back to the platform light theme.
private val PlayerDarkScheme = darkColorScheme(
    primary = Color(0xFF2475E8), onPrimary = Color.White, secondary = Color(0xFF57C7B8),
    background = Color(0xFF10141D), surface = Color(0xFF171D28), surfaceVariant = Color(0xFF252D3A),
    onSurface = Color(0xFFE8EDF5), onSurfaceVariant = Color(0xFFA6B0C0), outline = Color(0xFF3B4657)
)

/** Real display name for a media uri. Never returns a raw MediaStore id. */
private fun queryDisplayName(context: Context, uri: android.net.Uri): String? = runCatching {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null
    }
}.getOrNull() ?: DocumentFile.fromSingleUri(context, uri)?.name?.takeIf { it.isNotBlank() }

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("ProduceStateDoesNotAssignValue")
@Composable
internal fun MediaCenter(uri: android.net.Uri, fileName: String, fileSize: Long, onClose: () -> Unit, queue: List<Pair<android.net.Uri, String>> = emptyList()) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val frameCaptureScope = rememberCoroutineScope()
    var frameCaptureBusy by remember(uri) { mutableStateOf(false) }
    var capturedFrame by remember(uri) { mutableStateOf<Bitmap?>(null) }
    var capturedPositionMs by remember(uri) { mutableLongStateOf(0L) }
    var capturedVideoName by remember(uri) { mutableStateOf(fileName) }
    var captureFormat by remember(uri) { mutableStateOf("JPG") }
    var captureQuality by remember(uri) { mutableIntStateOf(95) }
    var captureSaving by remember(uri) { mutableStateOf(false) }
    var captureWasPlaying by remember(uri) { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val mediaSettings = remember(context) { context.getSharedPreferences("media_player_settings", Context.MODE_PRIVATE) }
    val mime = remember(uri, fileName) {
        DocumentFile.fromSingleUri(context, uri)?.type
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
    }
    val kind = remember(fileName, mime) { mediaKind(fileName, mime) }
    var speed by remember(uri) { mutableFloatStateOf(mediaSettings.getFloat("playback_speed", 1f).coerceIn(0.5f, 2f)) }
    var speedMenu by remember(uri) { mutableStateOf(false) }
    var volume by remember(uri) { mutableFloatStateOf(mediaSettings.getFloat("player_volume", 1f).coerceIn(0f, 1f)) }
    var audioPosition by remember(uri) { mutableLongStateOf(0L) }
    var audioDuration by remember(uri) { mutableLongStateOf(0L) }
    var audioSeekInProgress by remember(uri) { mutableStateOf(false) }
    var currentMediaUri by remember(uri) { mutableStateOf(uri) }
    var currentQueueIndex by remember(uri) { mutableIntStateOf(0) }
    var hasPreviousTrack by remember(uri) { mutableStateOf(false) }
    var hasNextTrack by remember(uri) { mutableStateOf(false) }
    var topOverflowMenu by remember(uri) { mutableStateOf(false) }
    // Per-track view state: keyed on the queue index too, so rotation /
    // fit / locks from one track never leak into the next.
    var fitMode by remember(uri, currentQueueIndex) { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var rotationDegrees by remember(uri, currentQueueIndex) { mutableIntStateOf(0) }
    var orientationLocked by remember(uri, currentQueueIndex) { mutableStateOf(false) }
    var controlsLocked by remember(uri, currentQueueIndex) { mutableStateOf(false) }
    var playlistMenu by remember(uri) { mutableStateOf(false) }
    var draggingSeek by remember(uri) { mutableStateOf(false) }
    var seekPreviewPosition by remember(uri) { mutableLongStateOf(0L) }
    var seekDragOffset by remember(uri) { mutableFloatStateOf(0f) }
    var sleepRemainingSeconds by remember(uri) {
        mutableIntStateOf(((PlaybackService.sleepRemainingMs() + 999L) / 1000L).toInt())
    }
    var videoControlsVisible by remember(uri) { mutableStateOf(true) }
    var videoPosition by remember(uri) { mutableLongStateOf(0L) }
    var videoDuration by remember(uri) { mutableLongStateOf(0L) }
    var videoBuffered by remember(uri) { mutableLongStateOf(0L) }
    var videoSeekInProgress by remember(uri) { mutableStateOf(false) }
    var videoIsPlaying by remember(uri) { mutableStateOf(false) }
    var videoBuffering by remember(uri) { mutableStateOf(false) }
    var audioBuffered by remember(uri) { mutableLongStateOf(0L) }
    var seekStartPosition by remember(uri) { mutableLongStateOf(0L) }
    var volumeDragAccum by remember(uri) { mutableFloatStateOf(0f) }
    var lastAudibleVolume by remember(uri) { mutableFloatStateOf(1f) }
    var sleepMenu by remember(uri) { mutableStateOf(false) }
    var gestureHint by remember(uri) { mutableStateOf("") }
    var inPip by remember(uri) { mutableStateOf(false) }
    var showEqualizer by remember(uri) { mutableStateOf(false) }
    var equalizerData by remember(uri) { mutableStateOf<EqualizerSnapshot?>(null) }
    var externalSubtitleName by remember(uri) { mutableStateOf<String?>(null) }
    var externalSubtitleTrackUri by remember(uri) { mutableStateOf<android.net.Uri?>(null) }
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    var shuffleEnabled by remember(uri) { mutableStateOf(mediaSettings.getBoolean("shuffle_enabled", false)) }
    // REPEAT_MODE_ALL (2) is the max, not REPEAT_MODE_ONE (1): clamping to
    // ONE would silently turn a saved "repeat all" into "repeat one".
    var repeatMode by remember(uri) { mutableIntStateOf(mediaSettings.getInt("repeat_mode", androidx.media3.common.Player.REPEAT_MODE_OFF).coerceIn(androidx.media3.common.Player.REPEAT_MODE_OFF, androidx.media3.common.Player.REPEAT_MODE_ALL)) }
    var audioIsPlaying by remember(uri) { mutableStateOf(false) }
    // Same prefs/keys the library uses, so a heart here shows there too.
    val favoritesPrefsName = if (kind == MediaKind.VIDEO) "video_library" else "audio_library"
    var favoriteUris by remember(uri, kind) {
        mutableStateOf(
            context.getSharedPreferences(favoritesPrefsName, Context.MODE_PRIVATE)
                .getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
        )
    }
    fun toggleCurrentFavorite() {
        val target = currentMediaUri.toString()
        // Merge with what is stored now (the library may have changed it
        // while this player was open) instead of overwriting from stale state.
        val stored = context.getSharedPreferences(favoritesPrefsName, Context.MODE_PRIVATE)
            .getStringSet("favorites", emptySet())?.toSet() ?: emptySet()
        val updated = stored.toMutableSet()
        if (!updated.add(target)) updated.remove(target)
        favoriteUris = updated
        context.getSharedPreferences(favoritesPrefsName, Context.MODE_PRIVATE)
            .edit().putStringSet("favorites", updated).apply()
    }
    var audioTitle by remember(uri) { mutableStateOf(fileName.substringBeforeLast(".")) }
    var audioArtist by remember(uri) { mutableStateOf("") }
    var audioAlbum by remember(uri) { mutableStateOf("") }
    var currentAudioUri by remember(uri) { mutableStateOf(uri) }
    val audioManager = remember(context) { context.getSystemService(Context.AUDIO_SERVICE) as AudioManager }
    val activity = remember(context) { context.findActivity() }
    var brightness by remember(uri) { mutableFloatStateOf(activity?.window?.attributes?.screenBrightness?.takeIf { it >= 0f } ?: 0.5f) }
    DisposableEffect(activity) {
        val originalBrightness = activity?.window?.attributes?.screenBrightness ?: -1f
        val originalOrientation = activity?.requestedOrientation ?: ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose {
            activity?.window?.attributes = activity.window.attributes.apply { screenBrightness = originalBrightness }
            activity?.requestedOrientation = originalOrientation
        }
    }
    val prefs = remember(context) { context.getSharedPreferences("media_resume", android.content.Context.MODE_PRIVATE) }
    val playlist = remember(uri, kind, queue) {
        val fromLibrary = queue.map { it.first }
        if (uri in fromLibrary && (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO)) fromLibrary
        else runCatching { DocumentFile.fromSingleUri(context, uri)?.parentFile?.listFiles()
            ?.filter { it.isFile && mediaKind(it.name ?: "", it.type) == kind && (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) }
            ?.sortedBy { it.name?.lowercase() ?: "" }?.map { it.uri }.orEmpty()
        }.getOrDefault(emptyList()).let { if (uri in it) it else listOf(uri) }
    }
    // uri -> real title. Seeded from the library queue; filled from
    // MediaStore for folder siblings. Raw ids are never shown.
    val queueNames = remember(uri) {
        mutableStateMapOf<android.net.Uri, String>().apply {
            putAll(queue.toMap())
            put(uri, fileName)
        }
    }
    val queueUris = remember(uri, kind, playlist) { mutableStateListOf<android.net.Uri>().apply { addAll(playlist) } }
    val startIndex = queueUris.indexOf(uri).coerceAtLeast(0)

    val sessionToken = remember(context) {
        SessionToken(context, ComponentName(context, PlaybackService::class.java))
    }
    var player by remember { mutableStateOf<MediaController?>(null) }
    fun cycleRepeatMode() {
        repeatMode = when (repeatMode) {
            androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
            androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE
            else -> androidx.media3.common.Player.REPEAT_MODE_OFF
        }
        mediaSettings.edit().putInt("repeat_mode", repeatMode).apply()
        player?.repeatMode = repeatMode
    }
    fun toggleShuffle() {
        shuffleEnabled = !shuffleEnabled
        mediaSettings.edit().putBoolean("shuffle_enabled", shuffleEnabled).apply()
        player?.shuffleModeEnabled = shuffleEnabled
    }
    // After a PlaybackException the player sits in STATE_IDLE; a bare
    // seek+play never recovers. Seek first, then prepare() the new item.
    // Play after the queue ended: a bare play() is dead in STATE_ENDED,
    // so restart the current item first.
    fun togglePlayPause() {
        val controller = player ?: return
        when {
            controller.isPlaying -> controller.pause()
            controller.playbackState == androidx.media3.common.Player.STATE_ENDED -> {
                controller.seekTo(controller.currentMediaItemIndex.coerceAtLeast(0), 0L)
                controller.prepare()
                controller.play()
            }
            else -> controller.play()
        }
    }
    fun skipToNextTrack() {
        val controller = player ?: return
        val needsPrepare = controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
            controller.playbackState == androidx.media3.common.Player.STATE_ENDED ||
            controller.playerError != null
        controller.seekToNextMediaItem()
        if (needsPrepare) { playbackError = null; controller.prepare() }
        controller.play()
    }
    fun skipToPreviousTrack() {
        val controller = player ?: return
        val needsPrepare = controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
            controller.playbackState == androidx.media3.common.Player.STATE_ENDED ||
            controller.playerError != null
        controller.seekToPreviousMediaItem()
        if (needsPrepare) { playbackError = null; controller.prepare() }
        controller.play()
    }
    fun selectQueueItem(index: Int) {
        val controller = player ?: return
        val needsPrepare = controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
            controller.playbackState == androidx.media3.common.Player.STATE_ENDED ||
            controller.playerError != null
        controller.seekTo(index, 0L)
        if (needsPrepare) { playbackError = null; controller.prepare() }
        controller.play()
    }
    val externalSubtitlePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { subtitleUri ->
        if (subtitleUri != null && kind == MediaKind.VIDEO) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    subtitleUri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION
                )
            }
            val extension = (DocumentFile.fromSingleUri(context, subtitleUri)?.name
                ?: subtitleUri.lastPathSegment.orEmpty()).substringAfterLast('.', "").lowercase()
            val subtitleMime = when (extension) {
                "srt" -> "application/x-subrip"
                "vtt" -> "text/vtt"
                "ssa", "ass" -> "text/x-ssa"
                "ttml", "xml" -> "application/ttml+xml"
                else -> null
            }
            if (subtitleMime == null) {
                android.widget.Toast.makeText(
                    context,
                    "စာတန်းထိုးဖိုင် မဟုတ်ပါ • Not a subtitle file (.srt, .vtt, .ass, .ttml)",
                    android.widget.Toast.LENGTH_LONG
                ).show()
                return@rememberLauncherForActivityResult
            }
            val controller = player
            val currentIndex = controller?.currentMediaItemIndex ?: -1
            val currentItem = controller?.currentMediaItem
            if (controller != null && currentItem != null && currentIndex >= 0) {
                val subtitle = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                    .setMimeType(subtitleMime)
                    .setLabel(DocumentFile.fromSingleUri(context, subtitleUri)?.name ?: "External subtitle")
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                controller.replaceMediaItem(
                    currentIndex,
                    currentItem.buildUpon()
                        .setSubtitleConfigurations(listOf(subtitle))
                        .build()
                )
                externalSubtitleName = DocumentFile.fromSingleUri(context, subtitleUri)?.name ?: "External subtitle"
                externalSubtitleTrackUri = currentItem.localConfiguration?.uri
            }
        }
    }
    fun removeExternalSubtitle() {
        val controller = player ?: return
        val index = controller.currentMediaItemIndex
        val item = controller.currentMediaItem ?: return
        if (index >= 0) {
            controller.replaceMediaItem(
                index,
                item.buildUpon().setSubtitleConfigurations(emptyList()).build()
            )
        }
        externalSubtitleName = null
        externalSubtitleTrackUri = null
    }
    // The external subtitle belongs to one track only: its name resets
    // when playback moves to a different track.
    LaunchedEffect(currentMediaUri) {
        if (externalSubtitleTrackUri != null && externalSubtitleTrackUri != currentMediaUri) {
            externalSubtitleName = null
            externalSubtitleTrackUri = null
        }
    }
    DisposableEffect(player) {
        val controller = player
        if (controller == null) return@DisposableEffect onDispose { }
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playbackError = "ဤဖိုင်ကို ဖွင့်၍ မရပါ။ စက်က မထောက်ပံ့သော အမျိုးအစား ဖြစ်နိုင်သည်။ • This file could not be played."
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_READY) playbackError = null
            }
        }
        controller.addListener(listener)
        onDispose { controller.removeListener(listener) }
    }

    DisposableEffect(sessionToken) {
        val future = MediaController.Builder(context, sessionToken).buildAsync()
        future.addListener({ player = runCatching { future.get() }.getOrNull() }, MoreExecutors.directExecutor())
        onDispose {
            MediaController.releaseFuture(future)
            player = null
        }
    }
    // Opening an image/PDF/text/archive must not re-apply speed, volume,
    // shuffle or repeat to whatever is playing in the background.
    LaunchedEffect(player, speed, shuffleEnabled, repeatMode, volume, kind) {
        if (kind != MediaKind.VIDEO && kind != MediaKind.AUDIO) return@LaunchedEffect
        player?.let { controller ->
            controller.setPlaybackSpeed(speed)
            controller.volume = volume
            controller.shuffleModeEnabled = shuffleEnabled
            controller.repeatMode = repeatMode
        }
    }

    val currentItemKey = remember(uri) { "current-item:" + uri.toString() }
    var lastSavedUri by remember(uri) { mutableStateOf<android.net.Uri?>(null) }
    var lastSavedPosition by remember(uri) { mutableLongStateOf(-1L) }
    fun savePlaybackState(controller: MediaController?) {
        // Never save background track state from a non-playable viewer.
        if (kind != MediaKind.VIDEO && kind != MediaKind.AUDIO) return
        if (controller == null || controller.currentMediaItem == null) return
        val currentUri = controller.currentMediaItem?.localConfiguration?.uri ?: return
        val rawPosition = controller.currentPosition.coerceAtLeast(0L)
        val duration = controller.duration
        val finished = controller.playbackState == androidx.media3.common.Player.STATE_ENDED ||
            (duration > 0L && rawPosition >= duration - 2_000L)
        // Only save while playing, when the position really moved (>2s,
        // e.g. a seek while paused), on a track change, or to clear the
        // resume point of a finished item. Paused polling must not keep
        // bumping history/resume.
        if (!controller.isPlaying && !finished && currentUri == lastSavedUri &&
            kotlin.math.abs(rawPosition - lastSavedPosition) <= 2_000L
        ) return
        // Finished (or effectively finished) items restart from 0 next
        // time instead of resuming at the end.
        val position = if (finished) 0L else rawPosition
        lastSavedUri = currentUri
        lastSavedPosition = rawPosition
        prefs.edit()
            .putString(currentItemKey, currentUri.toString())
            .putLong("position:" + currentUri.toString(), position)
            .apply()
        context.getSharedPreferences("media_history", Context.MODE_PRIVATE).edit()
            .putLong("watched:" + currentUri.toString(), System.currentTimeMillis())
            .apply()
    }

    LaunchedEffect(player, uri, kind, playlist) {
        val controller = player ?: return@LaunchedEffect
        if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
            // Reopening the item that is already loaded (e.g. from the
            // mini-player bar) must not restart it or lose the queue --
            // but only when the loaded queue still matches the requested
            // queue. A changed queue, ENDED or IDLE/error state is handled
            // explicitly instead of blindly reusing the old items.
            val loadedUris = (0 until controller.mediaItemCount).map {
                controller.getMediaItemAt(it).localConfiguration?.uri
            }
            // Reopening from the mini-player passes no queue (or a single
            // item): if that item is already loaded, keep the loaded queue
            // and position exactly as they are — never setMediaItems here.
            if (queue.size <= 1 && controller.mediaItemCount > 0 &&
                controller.currentMediaItem?.localConfiguration?.uri == uri
            ) {
                val loaded = loadedUris.filterNotNull()
                if (loaded.size == controller.mediaItemCount && loaded.isNotEmpty()) {
                    queueUris.clear()
                    queueUris.addAll(loaded)
                    loaded.forEachIndexed { index, itemUri ->
                        if (queueNames[itemUri] == null) {
                            queueNames[itemUri] =
                                controller.getMediaItemAt(index).mediaMetadata.title?.toString()
                                    ?.takeIf { it.isNotBlank() }
                                    ?: if (kind == MediaKind.AUDIO) "Track " + (index + 1)
                                       else "Video " + (index + 1)
                        }
                    }
                    currentQueueIndex = controller.currentMediaItemIndex.coerceAtLeast(0)
                    currentMediaUri = uri
                }
                if (controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
                    controller.playerError != null
                ) {
                    playbackError = null
                    controller.prepare()
                }
                if (controller.playbackState != androidx.media3.common.Player.STATE_ENDED) {
                    controller.playWhenReady = true
                }
                return@LaunchedEffect
            }
            val queueMatches = loadedUris == queueUris.toList()
            if (queueMatches &&
                controller.currentMediaItem?.localConfiguration?.uri == uri &&
                controller.mediaItemCount > 0
            ) {
                when {
                    controller.playbackState == androidx.media3.common.Player.STATE_ENDED -> {
                        controller.seekTo(startIndex, prefs.getLong("position:" + uri.toString(), 0L))
                        controller.prepare()
                    }
                    controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
                        controller.playerError != null -> {
                        playbackError = null
                        controller.prepare()
                    }
                }
                controller.playWhenReady = true
                return@LaunchedEffect
            }
            if (queueMatches && controller.mediaItemCount > 0) {
                controller.seekTo(startIndex, prefs.getLong("position:" + uri.toString(), 0L))
                if (controller.playbackState == androidx.media3.common.Player.STATE_IDLE ||
                    controller.playbackState == androidx.media3.common.Player.STATE_ENDED ||
                    controller.playerError != null
                ) {
                    playbackError = null
                    controller.prepare()
                }
                controller.playWhenReady = true
                return@LaunchedEffect
            }
            // Resume the explicitly opened item, not whatever track a
            // previous session happened to leave in the resume prefs.
            val resumeIndex = startIndex
            val resumePosition = prefs.getLong("position:" + uri.toString(), 0L)
            val resolvedNames = withContext(Dispatchers.IO) {
                queueUris.mapIndexed { index, itemUri ->
                    itemUri to (queueNames[itemUri]
                        ?: queryDisplayName(context, itemUri)
                        ?: if (kind == MediaKind.AUDIO) "Track " + (index + 1) else "Video " + (index + 1))
                }.toMap()
            }
            queueNames.putAll(resolvedNames)
            val items = queueUris.map { itemUri ->
                val itemName = resolvedNames[itemUri] ?: fileName
                val itemMime = runCatching {
                    context.contentResolver.getType(itemUri)
                        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                            itemName.substringAfterLast('.', "").lowercase()
                        )
                }.getOrNull()
                MediaItem.Builder().setUri(itemUri)
                    .apply { itemMime?.let { setMimeType(it) } }
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(if (kind == MediaKind.AUDIO) itemName.substringBeforeLast(".") else itemName)
                        .setMediaType(
                            if (kind == MediaKind.VIDEO)
                                androidx.media3.common.MediaMetadata.MEDIA_TYPE_VIDEO
                            else androidx.media3.common.MediaMetadata.MEDIA_TYPE_MUSIC
                        )
                        .build())
                    .build()
            }
            controller.setMediaItems(items, resumeIndex, resumePosition)
            controller.prepare()
            controller.playWhenReady = true
        }
    }

    // Transient gesture hint: shows briefly, then disappears on its own.
    LaunchedEffect(gestureHint) {
        if (gestureHint.isNotEmpty()) {
            kotlinx.coroutines.delay(1_100)
            gestureHint = ""
        }
    }

    // Track PiP so controls/overlays hide and only the video shows.
    LaunchedEffect(kind) {
        if (kind == MediaKind.VIDEO) {
            while (true) {
                inPip = activity?.isInPictureInPictureMode == true
                kotlinx.coroutines.delay(400)
            }
        }
    }

    fun pipParams(): PictureInPictureParams {
        val videoSize = player?.videoSize
        val width = videoSize?.width?.takeIf { it > 0 } ?: 16
        val height = videoSize?.height?.takeIf { it > 0 } ?: 9
        val ratio = (width.toFloat() / height.toFloat()).coerceIn(0.42f, 2.38f)
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational((ratio * 1000).toInt(), 1000))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(true)
        }
        return builder.build()
    }

    // Pressing Home during a video enters PiP automatically (Android 12+).
    LaunchedEffect(player, kind) {
        if (kind == MediaKind.VIDEO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching { activity?.setPictureInPictureParams(pipParams()) }
        }
    }
    DisposableEffect(kind) {
        onDispose {
            if (kind == MediaKind.VIDEO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching {
                    activity?.setPictureInPictureParams(
                        PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()
                    )
                }
            }
        }
    }

    // True fullscreen in landscape: system bars hide, swipe brings them back.
    DisposableEffect(isLandscape, kind, activity) {
        val window = activity?.window
        if (window != null && kind == MediaKind.VIDEO && isLandscape) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
            onDispose { controller.show(WindowInsetsCompat.Type.systemBars()) }
        } else {
            onDispose { }
        }
    }
    DisposableEffect(player, uri) {
        val controller = player
        onDispose { savePlaybackState(controller) }
    }

    // Persist the active playlist item and its position so recovery survives process death and track changes.
    LaunchedEffect(player, currentItemKey, kind) {
        if (kind != MediaKind.VIDEO && kind != MediaKind.AUDIO) return@LaunchedEffect
        val controller = player ?: return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(5_000)
            savePlaybackState(controller)
        }
    }
    // Sleep timer: the deadline lives in PlaybackService, so it still
    // pauses playback after this screen closes. The UI only mirrors the
    // remaining time while it is composed.
    LaunchedEffect(kind) {
        if (kind != MediaKind.VIDEO && kind != MediaKind.AUDIO) return@LaunchedEffect
        var previousSeconds = sleepRemainingSeconds
        while (true) {
            val remaining = ((PlaybackService.sleepRemainingMs() + 999L) / 1000L).toInt()
            if (previousSeconds in 1..2 && remaining == 0 && player?.isPlaying != true) {
                gestureHint = "အချိန်စေ့၍ ရပ်လိုက်သည် • Sleep timer • Paused"
            }
            previousSeconds = remaining
            sleepRemainingSeconds = remaining
            kotlinx.coroutines.delay(500L)
        }
    }
    // Orientation lock resets with the track (see per-track state above).
    LaunchedEffect(currentQueueIndex) {
        if (!orientationLocked) {
            activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
    // Auto-hide video controls in landscape fullscreen while playing.
    LaunchedEffect(videoControlsVisible, videoIsPlaying, isLandscape, controlsLocked, playbackError) {
        if (isLandscape && videoControlsVisible && videoIsPlaying && !controlsLocked && playbackError == null) {
            kotlinx.coroutines.delay(3_500L)
            videoControlsVisible = false
        }
    }

    LaunchedEffect(player, kind) {
        if (kind == MediaKind.AUDIO) {
            while (true) {
                audioDuration = (player?.duration ?: 0L).coerceAtLeast(0L)
                if (!audioSeekInProgress) {
                    audioPosition = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
                }
                audioIsPlaying = player?.isPlaying == true
                audioBuffered = (player?.bufferedPosition ?: 0L).coerceAtLeast(0L)
                currentMediaUri = player?.currentMediaItem?.localConfiguration?.uri ?: uri
                currentQueueIndex = player?.currentMediaItemIndex ?: 0
                hasPreviousTrack = player?.hasPreviousMediaItem() == true
                hasNextTrack = player?.hasNextMediaItem() == true
                currentAudioUri = player?.currentMediaItem?.localConfiguration?.uri ?: uri
                audioTitle = player?.currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: queueNames[currentAudioUri]?.substringBeforeLast(".") ?: fileName.substringBeforeLast(".")
                kotlinx.coroutines.delay(500)
            }
        }
    }

    LaunchedEffect(player, kind) {
        if (kind == MediaKind.VIDEO) {
            while (true) {
                videoDuration = (player?.duration ?: 0L).coerceAtLeast(0L)
                if (!videoSeekInProgress) {
                    videoPosition = (player?.currentPosition ?: 0L).coerceAtLeast(0L)
                }
                videoBuffered = (player?.bufferedPosition ?: 0L).coerceAtLeast(0L)
                videoIsPlaying = player?.isPlaying == true
                videoBuffering = player?.playbackState == androidx.media3.common.Player.STATE_BUFFERING
                currentMediaUri = player?.currentMediaItem?.localConfiguration?.uri ?: uri
                currentQueueIndex = player?.currentMediaItemIndex ?: 0
                hasPreviousTrack = player?.hasPreviousMediaItem() == true
                hasNextTrack = player?.hasNextMediaItem() == true
                kotlinx.coroutines.delay(250L)
            }
        }
    }

    // Read each active track's embedded metadata and artwork off the main thread.
    val trackMetadata by produceState<AudioTrackMetadata?>(null, currentAudioUri, kind) {
        // Drop the previous track's metadata immediately; produceState
        // otherwise keeps showing it until the new track is read.
        value = null
        value = if (kind != MediaKind.AUDIO) null else withContext(Dispatchers.IO) {
            runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, currentAudioUri)
                    val title = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                    val artist = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                        ?: retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUMARTIST)
                    val album = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM)
                    val artworkBytes = retriever.embeddedPicture?.let { bytes ->
                        val decoded = decodeAlbumArtwork(bytes)
                        if (decoded == null) null else {
                            val output = java.io.ByteArrayOutputStream()
                            decoded.compress(Bitmap.CompressFormat.JPEG, 85, output)
                            decoded.recycle()
                            output.toByteArray()
                        }
                    }
                    val artwork = artworkBytes?.let { bytes -> BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }
                    AudioTrackMetadata(currentAudioUri, title, artist, album, artwork, artworkBytes)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
        }
    }
    LaunchedEffect(trackMetadata, currentAudioUri, player) {
        // Only publish metadata tagged for the track actually playing.
        val metadata = trackMetadata?.takeIf { it.uri == currentAudioUri }
        audioArtist = metadata?.artist?.takeIf { it.isNotBlank() } ?: ""
        audioAlbum = metadata?.album.orEmpty()
        val embeddedTitle = metadata?.title?.takeIf { it.isNotBlank() }
        if (embeddedTitle != null) {
            audioTitle = embeddedTitle
        } else {
            audioTitle = queueNames[currentAudioUri]?.substringBeforeLast(".")
                ?: fileName.substringBeforeLast(".")
        }

        // Publish embedded tags and a reasonably sized cover image to the Android
        // MediaSession so the lock screen, Bluetooth displays and notification agree.
        val controller = player
        val currentItem = controller?.currentMediaItem
        val itemUri = currentItem?.localConfiguration?.uri
        if (controller != null && currentItem != null && itemUri == currentAudioUri) {
            val sessionMetadata = currentItem.mediaMetadata.buildUpon()
                .setTitle(
                    metadata?.title?.takeIf { it.isNotBlank() }
                        ?: currentItem.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
                        ?: itemUri?.let { queueNames[it] }?.substringBeforeLast('.')
                            ?.takeIf { it.isNotBlank() }
                        ?: "Unknown track"
                )
                .setArtist(metadata?.artist?.takeIf { it.isNotBlank() })
                .setAlbumTitle(metadata?.album?.takeIf { it.isNotBlank() })
                .apply {
                    val artworkBytes = metadata?.artworkBytes
                    if (artworkBytes != null) {
                        setArtworkData(artworkBytes, androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                    } else {
                        // Clear the previous track's cover from the session.
                        setArtworkData(null, androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
                        setArtworkUri(null)
                    }
                }
                .build()
            val itemIndex = controller.currentMediaItemIndex
            if (itemIndex >= 0) {
                controller.replaceMediaItem(itemIndex, currentItem.buildUpon().setMediaMetadata(sessionMetadata).build())
            }
        }
    }
    DisposableEffect(trackMetadata) {
        val artwork = trackMetadata?.artwork
        onDispose { if (artwork != null && !artwork.isRecycled) artwork.recycle() }
    }

    if (showEqualizer) {
      MaterialTheme(colorScheme = PlayerDarkScheme) {
        AlertDialog(
            onDismissRequest = { showEqualizer = false },
            title = { Text("အသံချိန် • Audio Equalizer") },
            text = {
                val info = equalizerData
                if (info == null) {
                    Text("ဤစက်တွင် အသံချိန် မရနိုင်ပါ • Equalizer is not available on this device.")
                } else {
                    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(if (info.enabled) "ဖွင့်ထား • Enabled" else "ပိတ်ထား • Disabled")
                            Switch(checked = info.enabled, onCheckedChange = {
                                PlaybackService.setEqualizerEnabled(it)
                                equalizerData = PlaybackService.snapshotEqualizer()
                            })
                        }
                        if (info.presets.isNotEmpty()) {
                            Row(
                                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                info.presets.forEachIndexed { index, preset ->
                                    FilterChip(
                                        selected = info.currentPreset == index,
                                        onClick = {
                                            // Choosing a preset turns the EQ on,
                                            // otherwise the choice is inaudible.
                                            PlaybackService.setEqualizerEnabled(true)
                                            PlaybackService.useEqualizerPreset(index)
                                            equalizerData = PlaybackService.snapshotEqualizer()
                                        },
                                        label = { Text(preset) }
                                    )
                                }
                            }
                        }
                        info.bandLevels.forEachIndexed { index, level ->
                            val frequency = info.bandFrequenciesHz.getOrNull(index) ?: 0
                            Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text(if (frequency >= 1000) "${frequency / 1000} kHz" else "$frequency Hz", style = MaterialTheme.typography.labelMedium)
                                    Text(String.format(java.util.Locale.US, "%+.1f dB", level / 100f), style = MaterialTheme.typography.labelMedium)
                                }
                                Slider(
                                    value = level.toFloat(),
                                    onValueChange = { value ->
                                        PlaybackService.setEqualizerBand(index, value.toInt(), persist = false)
                                        equalizerData = equalizerData?.copy(
                                            bandLevels = equalizerData!!.bandLevels.toMutableList().also { it[index] = value.toInt() },
                                            currentPreset = -1
                                        )
                                    },
                                    onValueChangeFinished = { PlaybackService.persistEqualizerSettings() },
                                    valueRange = info.minLevel.toFloat()..info.maxLevel.toFloat(),
                                    enabled = info.enabled
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showEqualizer = false }) { Text("ပြီး • Done") } }
        )
      }
    }
    // Frame capture export dialog: preview + format + quality, saved to
    // Pictures/Pro File Manager/Frame Captures (Exports hub + Gallery).
    capturedFrame?.let { frame ->
        // Recycle only after the preview dialog leaves composition (save
        // finished or dismissed), never while the preview is still drawn.
        DisposableEffect(frame) {
            onDispose { if (!frame.isRecycled) frame.recycle() }
        }
        MaterialTheme(colorScheme = PlayerDarkScheme) {
            AlertDialog(
                onDismissRequest = {
                    if (!captureSaving) {
                        // Drop the reference only: recycling here races the
                        // still-composed preview Image.
                        capturedFrame = null
                        if (captureWasPlaying) player?.play()
                    }
                },
                title = { Text("ပုံအဖြစ် သိမ်း • Save frame as photo") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(
                            bitmap = frame.asImageBitmap(),
                            contentDescription = "Captured frame preview",
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
                        )
                        Text(
                            "အချိန် " + formatCaptureTimestamp(capturedPositionMs) + " • " + frame.width + " × " + frame.height,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("ပုံအမျိုးအစား • Photo format", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("JPG", "PNG", "WebP").forEach { format ->
                                FilterChip(
                                    selected = captureFormat == format,
                                    onClick = { captureFormat = format },
                                    label = { Text(format) },
                                    enabled = !captureSaving
                                )
                            }
                        }
                        if (captureFormat != "PNG") {
                            Text("အရည်အသွေး • Quality", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(95 to "မြင့် High", 85 to "အလယ် Medium", 70 to "သေး Small").forEach { (quality, label) ->
                                    FilterChip(
                                        selected = captureQuality == quality,
                                        onClick = { captureQuality = quality },
                                        label = { Text(label) },
                                        enabled = !captureSaving
                                    )
                                }
                            }
                        } else {
                            Text("PNG: အရည်အသွေး အတိအကျ၊ ဖိုင်ကြီးမည်။",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "Exports • Frame Captures နှင့် Gallery တွင် သိမ်းမည်။",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                confirmButton = {
                    TextButton(enabled = !captureSaving, onClick = {
                        captureSaving = true
                        val format = captureFormat
                        val quality = captureQuality
                        val positionMs = capturedPositionMs
                        val videoName = capturedVideoName
                        frameCaptureScope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    saveCapturedFrame(context, frame, videoName, positionMs, format, quality)
                                }
                            }
                            captureSaving = false
                            capturedFrame = null
                            if (captureWasPlaying) player?.play()
                            result.onSuccess { savedName ->
                                android.widget.Toast.makeText(
                                    context,
                                    "Saved $savedName to Exports • Frame Captures",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }.onFailure { error ->
                                android.widget.Toast.makeText(
                                    context,
                                    error.message ?: "Could not save the frame. Please try again.",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }) { Text(if (captureSaving) "သိမ်းနေသည်…" else "သိမ်း • Save photo") }
                },
                dismissButton = {
                    TextButton(enabled = !captureSaving, onClick = {
                        capturedFrame = null
                        if (captureWasPlaying) player?.play()
                    }) { Text("မလုပ် • Cancel") }
                }
            )
        }
    }


    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      MaterialTheme(colorScheme = PlayerDarkScheme) {
        Surface(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), color = Color(0xFF080B12)) {
            Column(Modifier.fillMaxSize()) {
                if (!inPip && !controlsLocked && (kind != MediaKind.VIDEO || !isLandscape || videoControlsVisible)) {
                Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 4.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "ပိတ် • Close", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        // Title follows the queue, not just the file first opened.
                        Text(
                            if (kind == MediaKind.AUDIO) audioTitle
                            else queueNames[currentMediaUri] ?: fileName,
                            color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            if ((kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) && queueUris.size > 1)
                                "${kind.name} • ${currentQueueIndex + 1} of ${queueUris.size}" +
                                    (externalSubtitleName?.let { " • စာတန်းထိုး: $it" } ?: "")
                            else "${kind.name} • ${mediaFormatBytes(fileSize)}" +
                                (externalSubtitleName?.let { " • စာတန်းထိုး: $it" } ?: ""),
                            color = Color.LightGray, style = MaterialTheme.typography.labelSmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
                        val isFavorite = currentMediaUri.toString() in favoriteUris
                        IconButton(onClick = { toggleCurrentFavorite() }) {
                            Icon(
                                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                if (isFavorite) "အကြိုက်ဆုံးမှ ဖယ် • Remove favorite" else "အကြိုက်ဆုံး • Add favorite",
                                tint = if (isFavorite) Color(0xFFFF8A80) else Color.White
                            )
                        }
                    }
                    if (kind == MediaKind.VIDEO) {
                        TextButton(onClick = {
                            if (!frameCaptureBusy) {
                                val controller = player
                                val captureUri = controller?.currentMediaItem?.localConfiguration?.uri ?: uri
                                val capturePositionMs = controller?.currentPosition ?: 0L
                                captureWasPlaying = controller?.isPlaying == true
                                controller?.pause()
                                frameCaptureBusy = true
                                frameCaptureScope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val retriever = MediaMetadataRetriever()
                                            try {
                                                retriever.setDataSource(context, captureUri)
                                                retriever.getFrameAtTime(capturePositionMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                                                    ?: retriever.getFrameAtTime(capturePositionMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                                    ?: error("This frame could not be captured. Try pausing on a clearer moment.")
                                            } finally {
                                                retriever.release()
                                            }
                                        }
                                    }
                                    frameCaptureBusy = false
                                    result.onSuccess { rawFrame ->
                                        // Cap the long side at 2560px so a 4K
                                        // frame cannot blow up memory/preview.
                                        val longSide = maxOf(rawFrame.width, rawFrame.height)
                                        val frame = if (longSide > 2560) {
                                            val scale = 2560f / longSide.toFloat()
                                            val scaled = Bitmap.createScaledBitmap(
                                                rawFrame,
                                                (rawFrame.width * scale).toInt().coerceAtLeast(1),
                                                (rawFrame.height * scale).toInt().coerceAtLeast(1),
                                                true
                                            )
                                            if (scaled !== rawFrame) rawFrame.recycle()
                                            scaled
                                        } else rawFrame
                                        capturedFrame = frame
                                        capturedPositionMs = capturePositionMs
                                        capturedVideoName = queueNames[captureUri] ?: fileName
                                    }.onFailure { error ->
                                        if (captureWasPlaying) player?.play()
                                        android.widget.Toast.makeText(context, error.message ?: "Could not capture frame.", android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }, enabled = !frameCaptureBusy) {
                            if (frameCaptureBusy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Default.PhotoCamera, "ပုံဖမ်း • Capture frame", tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ပုံ", color = Color.White, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                        }
                    }
                    if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
                        TextButton(onClick = { playlistMenu = true }) {
                            Icon(Icons.Default.QueueMusic, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("" + queueUris.size, color = Color.White, maxLines = 1, softWrap = false)
                        }
                        if (playlistMenu) {
                            AlertDialog(
                                onDismissRequest = { playlistMenu = false },
                                title = {
                                    Column {
                                        Text("စာရင်း • Queue • " + queueUris.size)
                                        Text(
                                            listOfNotNull(
                                                if (shuffleEnabled) "ကျပန်း ဖွင့် • Shuffle on" else null,
                                                when (repeatMode) {
                                                    androidx.media3.common.Player.REPEAT_MODE_ONE -> "တစ်ပုဒ် ထပ် • Repeat one"
                                                    androidx.media3.common.Player.REPEAT_MODE_ALL -> "အားလုံး ထပ် • Repeat all"
                                                    else -> null
                                                }
                                            ).joinToString(" • ").ifBlank { "ဖွင့်ရန် နှိပ်ပါ • Tap a title to play it" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                },
                                text = {
                                    LazyColumn(Modifier.heightIn(max = 440.dp)) {
                                        itemsIndexed(queueUris, key = { index, itemUri -> index.toString() + ":" + itemUri.toString() }) { index, itemUri ->
                                            val isCurrent = index == currentQueueIndex
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .clip(RoundedCornerShape(10.dp))
                                                    .background(if (isCurrent) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                                                    .clickable { selectQueueItem(index); playlistMenu = false }
                                                    .padding(vertical = 2.dp, horizontal = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (isCurrent) {
                                                    Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                                } else {
                                                    Spacer(Modifier.width(20.dp))
                                                }
                                                Text("${index + 1}.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                Text(
                                                    (queueNames[itemUri] ?: if (kind == MediaKind.AUDIO) "Track " + (index + 1) else "Video " + (index + 1)) +
                                                        if (isCurrent) "  •  ဖွင့်နေသည်" else "",
                                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                                IconButton(onClick = { selectQueueItem(index); playlistMenu = false }) {
                                                    Icon(Icons.Default.PlayCircle, "ဖွင့် • Play")
                                                }
                                                IconButton(
                                                    enabled = index > 0,
                                                    onClick = {
                                                        player?.moveMediaItem(index, index - 1)
                                                        val moved = queueUris.removeAt(index)
                                                        queueUris.add(index - 1, moved)
                                                    }
                                                ) { Icon(Icons.Default.KeyboardArrowUp, "အပေါ်ရွှေ့ • Move up") }
                                                IconButton(
                                                    enabled = index < queueUris.lastIndex,
                                                    onClick = {
                                                        player?.moveMediaItem(index, index + 1)
                                                        val moved = queueUris.removeAt(index)
                                                        queueUris.add(index + 1, moved)
                                                    }
                                                ) { Icon(Icons.Default.KeyboardArrowDown, "အောက်ရွှေ့ • Move down") }
                                                IconButton(
                                                    enabled = queueUris.size > 1 && !isCurrent,
                                                    onClick = {
                                                        player?.removeMediaItem(index)
                                                        queueUris.removeAt(index)
                                                    }
                                                ) { Icon(Icons.Default.Close, "စာရင်းမှ ဖယ် • Remove from queue") }
                                            }
                                        }
                                    }
                                },
                                confirmButton = { TextButton(onClick = { playlistMenu = false }) { Text("ပြီး • Done") } }
                            )
                        }
                        Box {
                            TextButton(onClick = { sleepMenu = true }) { Icon(Icons.Default.Bedtime, null, tint = Color.White, modifier = Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text(if (sleepRemainingSeconds > 0) mediaClock(sleepRemainingSeconds * 1000L) else "အချိန်", color = Color.White, maxLines = 1, softWrap = false) }
                            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                                listOf(0, 5, 10, 15, 30, 45, 60, 90).forEach { minutes ->
                                    DropdownMenuItem(
                                        text = { Text(if (minutes == 0) "ဖျက် • Cancel timer" else minutes.toString() + " မိနစ် • minutes") },
                                        leadingIcon = {
                                            if (minutes == 0 && sleepRemainingSeconds == 0) Icon(Icons.Default.Check, null)
                                            else if (minutes > 0 && sleepRemainingSeconds in (minutes * 60 - 30)..(minutes * 60)) Icon(Icons.Default.Check, null)
                                        },
                                        onClick = {
                                            // Deadline held by the service: it
                                            // survives closing this player.
                                            PlaybackService.setSleepTimerMinutes(minutes)
                                            sleepRemainingSeconds = minutes * 60
                                            sleepMenu = false
                                        }
                                    )
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { speedMenu = true }) { Text(if (speed == 1f) "1×" else "${speed}×", color = Color.White, maxLines = 1, softWrap = false) }
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { value ->
                                    DropdownMenuItem(
                                        text = { Text(if (value == 1f) "1× ပုံမှန် • Normal" else "${value}×") },
                                        leadingIcon = { if (speed == value) Icon(Icons.Default.Check, null) },
                                        onClick = {
                                            speed = value; mediaSettings.edit().putFloat("playback_speed", value).apply(); player?.setPlaybackSpeed(value); speedMenu = false
                                        }
                                    )
                                }
                            }
                        }
                        // Secondary actions live in overflow so the top bar
                        // stays capped: rotate / orientation / controls-lock
                        // / audio track / subtitles / PiP.
                        Box {
                            IconButton(onClick = { topOverflowMenu = true }) {
                                Icon(Icons.Default.MoreVert, "နောက်ထပ် • More options", tint = Color.White)
                            }
                            DropdownMenu(expanded = topOverflowMenu, onDismissRequest = { topOverflowMenu = false }) {
                                if (kind == MediaKind.VIDEO) {
                                    DropdownMenuItem(
                                        text = { Text("လှည့် • Rotate video") },
                                        leadingIcon = { Icon(Icons.Default.ScreenRotation, null) },
                                        onClick = { rotationDegrees = (rotationDegrees + 90) % 360; topOverflowMenu = false }
                                    )
                                    DropdownMenuItem(
                                        text = { Text(if (orientationLocked) "မျက်နှာပြင် သော့ဖွင့် • Unlock orientation" else "မျက်နှာပြင် သော့ခတ် • Lock orientation") },
                                        leadingIcon = { Icon(Icons.Default.ScreenLockRotation, null) },
                                        onClick = {
                                            orientationLocked = !orientationLocked
                                            activity?.requestedOrientation = if (orientationLocked) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                            topOverflowMenu = false
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("ခလုတ်များ သော့ခတ် • Lock controls") },
                                        leadingIcon = { Icon(Icons.Default.LockOpen, null) },
                                        onClick = { controlsLocked = true; topOverflowMenu = false }
                                    )
                                }
                                val hasAudioTracks = player?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_AUDIO && it.isSupported } == true
                                if (hasAudioTracks) {
                                    DropdownMenuItem(
                                        text = { Text("အသံလမ်းကြောင်း • Audio track") },
                                        leadingIcon = { Icon(Icons.Default.Audiotrack, null) },
                                        onClick = {
                                            topOverflowMenu = false
                                            player?.let { controller ->
                                                runCatching { TrackSelectionDialogBuilder(context, "အသံလမ်းကြောင်း • Audio track", controller, C.TRACK_TYPE_AUDIO).build().show() }
                                            }
                                        }
                                    )
                                }
                                if (kind == MediaKind.VIDEO) {
                                    DropdownMenuItem(
                                        text = { Text("စာတန်းထိုး ထည့် • Load subtitle") },
                                        leadingIcon = { Icon(Icons.Default.Subtitles, null) },
                                        onClick = { topOverflowMenu = false; externalSubtitlePicker.launch(arrayOf("*/*")) }
                                    )
                                    val hasTextTracks = player?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT && it.isSupported } == true
                                    if (hasTextTracks) {
                                        DropdownMenuItem(
                                            text = { Text("စာတန်းထိုး ရွေး • Subtitle track") },
                                            leadingIcon = { Icon(Icons.Default.ClosedCaption, null) },
                                            onClick = {
                                                topOverflowMenu = false
                                                player?.let { controller ->
                                                    runCatching { TrackSelectionDialogBuilder(context, "စာတန်းထိုး • Subtitle track", controller, C.TRACK_TYPE_TEXT).build().show() }
                                                }
                                            }
                                        )
                                    }
                                    if (externalSubtitleName != null) {
                                        DropdownMenuItem(
                                            text = { Text("စာတန်းထိုး ဖယ် • Remove subtitle") },
                                            leadingIcon = { Icon(Icons.Default.Close, null) },
                                            onClick = { topOverflowMenu = false; removeExternalSubtitle() }
                                        )
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        DropdownMenuItem(
                                            text = { Text("ပုံသေးမျက်နှာပြင် • Picture-in-picture") },
                                            leadingIcon = { Icon(Icons.Default.OpenInNew, null) },
                                            onClick = {
                                                topOverflowMenu = false
                                                runCatching { activity?.enterPictureInPictureMode(pipParams()) }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
                when (kind) {
                    MediaKind.VIDEO, MediaKind.AUDIO -> {
                        if (kind == MediaKind.VIDEO) {
                            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            AndroidView(factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    this.player = player
                                    // Custom Compose controls below: the gesture
                                    // layer would otherwise swallow every touch
                                    // meant for PlayerView's built-in controller.
                                    useController = false
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_NEVER)
                                    setKeepContentOnPlayerReset(true)
                                    resizeMode = fitMode
                                    keepScreenOn = false
                                }
                            }, update = { it.player = player; it.resizeMode = fitMode; it.useController = false; it.keepScreenOn = videoIsPlaying }, modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotationDegrees.toFloat() })
                            if (!controlsLocked && !inPip) {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(0.22f).pointerInput(uri) {
                                    detectVerticalDragGestures { change, dragAmount ->
                                        change.consume()
                                        brightness = (brightness - dragAmount / 900f).coerceIn(0.05f, 1f)
                                        activity?.window?.attributes = activity.window.attributes.apply { screenBrightness = brightness }
                                        gestureHint = "အလင်း • Brightness " + (brightness * 100).toInt() + "%"
                                    }
                                })
                                Box(Modifier.fillMaxHeight().weight(1f).pointerInput(uri, player) {
                                    detectTapGestures(
                                        onTap = { videoControlsVisible = !videoControlsVisible },
                                        onDoubleTap = { offset ->
                                            player?.let { controller ->
                                                val delta = if (offset.x < size.width / 2) -10_000L else 10_000L
                                                val target = controller.currentPosition + delta
                                                controller.seekTo(
                                                    if (controller.duration > 0L)
                                                        target.coerceIn(0L, controller.duration)
                                                    else target.coerceAtLeast(0L)
                                                )
                                                gestureHint = if (delta < 0) "-10s" else "+10s"
                                            }
                                        }
                                    )
                                }.pointerInput(uri, player) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            seekStartPosition = player?.currentPosition ?: 0L
                                            seekPreviewPosition = seekStartPosition
                                            seekDragOffset = 0f
                                            draggingSeek = true
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            seekDragOffset += dragAmount
                                            val duration = (player?.duration ?: 0L).coerceAtLeast(0L)
                                            val base = seekStartPosition
                                            val limit = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                            seekPreviewPosition = (base + (seekDragOffset * 100f).toLong()).coerceIn(0L, limit)
                                            gestureHint = "ရွှေ့ • Seek • " + mediaClock(seekPreviewPosition)
                                        },
                                        onDragEnd = {
                                            player?.seekTo(seekPreviewPosition)
                                            draggingSeek = false
                                            gestureHint = mediaClock(seekPreviewPosition)
                                        },
                                        onDragCancel = { draggingSeek = false; seekDragOffset = 0f }
                                    )
                                })
                                Box(Modifier.fillMaxHeight().fillMaxWidth(0.28f).pointerInput(uri) {
                                    detectVerticalDragGestures { change, dragAmount ->
                                        change.consume()
                                        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                                        val current = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                                        // Accumulate sub-step drags; truncating each
                                        // event made the gesture feel dead.
                                        volumeDragAccum += -dragAmount / 45f
                                        val steps = volumeDragAccum.toInt()
                                        if (steps != 0) volumeDragAccum -= steps
                                        val next = (current + steps).coerceIn(0, max)
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                        // System volume only. Writing this into
                                        // `volume` would also attenuate the
                                        // player (double attenuation) and leak
                                        // into the persisted player volume.
                                        gestureHint = "အသံ • Volume " +
                                            (next * 100 / max.coerceAtLeast(1)) + "%"
                                    }
                                })
                            }
                            }
                            if (gestureHint.isNotEmpty() || draggingSeek) {
                                Surface(
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 14.dp),
                                    color = Color.Black.copy(alpha = 0.6f),
                                    shape = MaterialTheme.shapes.extraLarge
                                ) {
                                    Text(
                                        if (draggingSeek) "ရွှေ့ • Seek • " + mediaClock(seekPreviewPosition) else gestureHint,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                    )
                                }
                            }
                            if (videoBuffering && playbackError == null && !inPip) {
                                CircularProgressIndicator(
                                    modifier = Modifier.align(Alignment.Center).size(48.dp),
                                    color = Color.White, strokeWidth = 3.dp
                                )
                            }
                            if (!videoIsPlaying && !videoBuffering && playbackError == null &&
                                videoControlsVisible && !controlsLocked && !inPip) {
                                FilledIconButton(
                                    onClick = { togglePlayPause() },
                                    modifier = Modifier.align(Alignment.Center).size(72.dp),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = Color.Black.copy(alpha = 0.55f),
                                        contentColor = Color.White
                                    )
                                ) {
                                    Icon(Icons.Default.PlayArrow, "ဖွင့် • Play", modifier = Modifier.size(44.dp))
                                }
                            }
                            if (videoControlsVisible && !controlsLocked && !inPip && playbackError == null) {
                                Column(
                                    Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                                            )
                                        )
                                        .padding(horizontal = 14.dp, vertical = 8.dp)
                                ) {
                                    Slider(
                                        value = if (videoDuration > 0L) videoPosition.coerceAtMost(videoDuration).toFloat() else 0f,
                                        onValueChange = {
                                            videoSeekInProgress = true
                                            videoPosition = it.toLong()
                                        },
                                        onValueChangeFinished = {
                                            if (videoDuration > 0L) {
                                                player?.seekTo(videoPosition.coerceIn(0L, videoDuration))
                                            }
                                            videoSeekInProgress = false
                                        },
                                        enabled = videoDuration > 0L,
                                        valueRange = 0f..videoDuration.coerceAtLeast(1L).toFloat(),
                                        colors = SliderDefaults.colors(
                                            thumbColor = Color.White,
                                            activeTrackColor = MaterialTheme.colorScheme.primary,
                                            inactiveTrackColor = Color.White.copy(alpha = 0.30f)
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    // Buffered amount, from ExoPlayer's real bufferedPosition.
                                    LinearProgressIndicator(
                                        progress = {
                                            if (videoDuration > 0L)
                                                (videoBuffered.toFloat() / videoDuration.toFloat()).coerceIn(0f, 1f)
                                            else 0f
                                        },
                                        modifier = Modifier.fillMaxWidth().height(3.dp),
                                        color = MaterialTheme.colorScheme.secondary,
                                        trackColor = Color.White.copy(alpha = 0.18f)
                                    )
                                    Row(
                                        Modifier.fillMaxWidth().padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(mediaClock(videoPosition), color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                        Text(
                                            "-" + mediaClock((videoDuration - videoPosition).coerceAtLeast(0L)) +
                                                " / " + mediaClock(videoDuration),
                                            color = Color.White, style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                    Row(
                                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(onClick = { toggleShuffle() }) {
                                            Icon(Icons.Default.Shuffle, "ကျပန်း • Shuffle", tint = if (shuffleEnabled) Color(0xFF8CB8FF) else Color.LightGray)
                                        }
                                        IconButton(onClick = { skipToPreviousTrack() }, enabled = hasPreviousTrack) {
                                            Icon(Icons.Default.SkipPrevious, "အရင် • Previous", tint = Color.White, modifier = Modifier.size(32.dp))
                                        }
                                        IconButton(onClick = { player?.let { it.seekTo((it.currentPosition - 10_000L).coerceAtLeast(0L)) } }) {
                                            Icon(Icons.Default.Replay10, "၁၀ စက္ကန့် နောက် • Back 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                                        }
                                        FilledIconButton(
                                            onClick = { togglePlayPause() },
                                            modifier = Modifier.size(58.dp)
                                        ) {
                                            Icon(
                                                if (videoIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                if (videoIsPlaying) "ခဏရပ် • Pause" else "ဖွင့် • Play",
                                                modifier = Modifier.size(34.dp)
                                            )
                                        }
                                        IconButton(onClick = {
                                            val duration = player?.duration ?: 0L
                                            val target = (player?.currentPosition ?: 0L) + 10_000L
                                            player?.seekTo(if (duration > 0L) target.coerceAtMost(duration) else target)
                                        }) {
                                            Icon(Icons.Default.Forward10, "၁၀ စက္ကန့် ရှေ့ • Forward 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                                        }
                                        IconButton(onClick = { skipToNextTrack() }, enabled = hasNextTrack) {
                                            Icon(Icons.Default.SkipNext, "နောက် • Next", tint = Color.White, modifier = Modifier.size(32.dp))
                                        }
                                        IconButton(onClick = { cycleRepeatMode() }) {
                                            Icon(
                                                if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE)
                                                    Icons.Default.RepeatOne else Icons.Default.Repeat,
                                                "ထပ်ဖွင့် • Repeat",
                                                tint = if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_OFF)
                                                    Color.LightGray else Color(0xFF8CB8FF)
                                            )
                                        }
                                        TextButton(onClick = {
                                            // Fit <-> Zoom only. Fill would stretch and
                                            // distort the picture, so it is not offered.
                                            fitMode = if (fitMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                            else AspectRatioFrameLayout.RESIZE_MODE_FIT
                                        }) {
                                            Text(
                                                if (fitMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) "ချဲ့ Zoom" else "ကိုက် Fit",
                                                color = Color.White, maxLines = 1, softWrap = false
                                            )
                                        }
                                    }
                                    val modeLabel = listOfNotNull(
                                        if (shuffleEnabled) "ကျပန်း • Shuffle on" else null,
                                        when (repeatMode) {
                                            androidx.media3.common.Player.REPEAT_MODE_ONE -> "တစ်ပုဒ် ထပ် • Repeat one"
                                            androidx.media3.common.Player.REPEAT_MODE_ALL -> "အားလုံး ထပ် • Repeat all"
                                            else -> null
                                        },
                                        if (speed != 1f) "${speed}× အမြန်နှုန်း" else null
                                    ).joinToString(" • ")
                                    if (modeLabel.isNotEmpty()) {
                                        Text(
                                            modeLabel, color = Color(0xFFB9C4D4),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.align(Alignment.CenterHorizontally)
                                        )
                                    }
                                }
                            }
                            playbackError?.let { errorText ->
                                Surface(
                                    modifier = Modifier.align(Alignment.Center).padding(20.dp),
                                    color = Color(0xE61B2432),
                                    shape = MaterialTheme.shapes.large
                                ) {
                                    Column(
                                        modifier = Modifier.padding(18.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Default.ErrorOutline, null, tint = Color(0xFFFFB4AB), modifier = Modifier.size(30.dp))
                                        Text("ဖွင့်၍ မရပါ • Unable to play this video", color = Color.White, style = MaterialTheme.typography.titleMedium)
                                        Text(errorText, color = Color(0xFFD1D5DB), style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { playbackError = null; player?.prepare(); player?.play() }) { Text("ပြန်စမ်း • Retry") }
                                            TextButton(onClick = onClose) { Text("ပိတ် • Close") }
                                        }
                                    }
                                }
                            }
                            if (controlsLocked && !inPip) {
                                Surface(modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 18.dp), color = Color.Black.copy(alpha = 0.55f), shape = MaterialTheme.shapes.extraLarge, onClick = { controlsLocked = false }) {
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Lock, null, tint = Color.White)
                                        Spacer(Modifier.width(8.dp))
                                        Text("သော့ခတ်ထားသည် • ဖွင့်ရန် နှိပ်ပါ • Locked, tap to unlock", color = Color.White, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                            }
                        } else {
                            // Now-playing: blurred artwork backdrop (real embedded
                            // art only), large cover, scrollable so landscape /
                            // small screens never clip the controls.
                            val albumArtUri by produceState<android.net.Uri?>(null, currentAudioUri) {
                                value = null
                                value = withContext(Dispatchers.IO) {
                                    runCatching {
                                        context.contentResolver.query(
                                            currentAudioUri,
                                            arrayOf(MediaStore.Audio.Media.ALBUM_ID), null, null, null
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
                            val artworkBitmap = trackMetadata?.takeIf { it.uri == currentAudioUri }?.artwork?.takeIf { !it.isRecycled }
                            BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                                val artworkSize = minOf(maxWidth * 0.68f, 248.dp)
                                if (artworkBitmap != null) {
                                    Image(
                                        bitmap = artworkBitmap.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                            .graphicsLayer { scaleX = 1.25f; scaleY = 1.25f; alpha = 0.45f }
                                            .blur(48.dp)
                                    )
                                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)))
                                } else {
                                    Box(
                                        Modifier.fillMaxSize().background(
                                            Brush.verticalGradient(
                                                listOf(Color(0xFF17243A), Color(0xFF080B12))
                                            )
                                        )
                                    )
                                }
                                Column(
                                    Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                                        .padding(horizontal = 16.dp, vertical = 16.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Surface(
                                        modifier = Modifier.size(artworkSize),
                                        shape = RoundedCornerShape(24.dp),
                                        color = Color(0xFF17243A),
                                        shadowElevation = 14.dp
                                    ) {
                                        when {
                                            artworkBitmap != null -> Image(
                                                bitmap = artworkBitmap.asImageBitmap(),
                                                contentDescription = "Album artwork",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            albumArtUri != null -> AsyncImage(
                                                model = albumArtUri,
                                                contentDescription = "Album artwork",
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            else -> Box(contentAlignment = Alignment.Center) {
                                                Icon(Icons.Default.Album, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(150.dp))
                                                Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(58.dp))
                                            }
                                        }
                                    }
                                    Text(
                                        audioTitle, color = Color.White,
                                        modifier = Modifier.padding(top = 6.dp),
                                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        audioArtist.ifBlank { "အဆိုတော် မသိ • Unknown artist" },
                                        color = Color(0xFFD7DEE9),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (audioAlbum.isNotBlank()) {
                                        Text(
                                            audioAlbum, color = Color(0xFF9CA3AF),
                                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.labelMedium
                                        )
                                    }
                                    playbackError?.let { errorText ->
                                        Surface(color = Color(0xE61B2432), shape = MaterialTheme.shapes.large) {
                                            Column(
                                                Modifier.padding(14.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                                verticalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                Text("ဖွင့်၍ မရပါ • Unable to play this track", color = Color.White, style = MaterialTheme.typography.titleSmall)
                                                Text(errorText, color = Color(0xFFD1D5DB), style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    OutlinedButton(onClick = { playbackError = null; player?.prepare(); player?.play() }) { Text("ပြန်စမ်း • Retry") }
                                                    TextButton(onClick = {
                                                        if (queueUris.size > 1) skipToNextTrack()
                                                    }) { Text("ကျော် • Skip") }
                                                }
                                            }
                                        }
                                    }
                                    Column(Modifier.fillMaxWidth()) {
                                        Slider(
                                            value = if (audioDuration > 0L) audioPosition.coerceAtMost(audioDuration).toFloat() else 0f,
                                            onValueChange = {
                                                audioSeekInProgress = true
                                                audioPosition = it.toLong()
                                            },
                                            onValueChangeFinished = {
                                                if (audioDuration > 0L) {
                                                    player?.seekTo(audioPosition.coerceIn(0L, audioDuration))
                                                }
                                                audioSeekInProgress = false
                                            },
                                            enabled = audioDuration > 0L,
                                            valueRange = 0f..audioDuration.coerceAtLeast(1L).toFloat(),
                                            colors = SliderDefaults.colors(
                                                thumbColor = Color.White,
                                                activeTrackColor = MaterialTheme.colorScheme.primary,
                                                inactiveTrackColor = Color.White.copy(alpha = 0.28f)
                                            ),
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        LinearProgressIndicator(
                                            progress = {
                                                if (audioDuration > 0L)
                                                    (audioBuffered.toFloat() / audioDuration.toFloat()).coerceIn(0f, 1f)
                                                else 0f
                                            },
                                            modifier = Modifier.fillMaxWidth().height(3.dp),
                                            color = MaterialTheme.colorScheme.secondary,
                                            trackColor = Color.White.copy(alpha = 0.16f)
                                        )
                                        Row(
                                            Modifier.fillMaxWidth().padding(top = 5.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text(mediaClock(audioPosition), color = Color.White, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                                            Text(mediaClock(audioDuration), color = Color.White, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        IconButton(onClick = { toggleShuffle() }) {
                                            Icon(Icons.Default.Shuffle, "ကျပန်း • Shuffle", tint = if (shuffleEnabled) Color(0xFF8CB8FF) else Color.LightGray)
                                        }
                                        IconButton(onClick = { skipToPreviousTrack() }, enabled = hasPreviousTrack) {
                                            Icon(Icons.Default.SkipPrevious, "အရင် • Previous", tint = Color.White, modifier = Modifier.size(30.dp))
                                        }
                                        IconButton(onClick = { player?.seekTo((player?.currentPosition ?: 0L).minus(10_000L).coerceAtLeast(0L)) }) {
                                            Icon(Icons.Default.Replay10, "၁၀ စက္ကန့် နောက် • Back 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                                        }
                                        FilledIconButton(
                                            onClick = { togglePlayPause() },
                                            modifier = Modifier.size(56.dp)
                                        ) {
                                            Icon(
                                                if (audioIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                                if (audioIsPlaying) "ခဏရပ် • Pause" else "ဖွင့် • Play",
                                                modifier = Modifier.size(32.dp)
                                            )
                                        }
                                        IconButton(onClick = {
                                            val duration = player?.duration ?: 0L
                                            val target = (player?.currentPosition ?: 0L) + 10_000L
                                            player?.seekTo(if (duration > 0L) target.coerceAtMost(duration) else target)
                                        }) {
                                            Icon(Icons.Default.Forward10, "၁၀ စက္ကန့် ရှေ့ • Forward 10s", tint = Color.White, modifier = Modifier.size(28.dp))
                                        }
                                        IconButton(onClick = { skipToNextTrack() }, enabled = hasNextTrack) {
                                            Icon(Icons.Default.SkipNext, "နောက် • Next", tint = Color.White, modifier = Modifier.size(30.dp))
                                        }
                                        IconButton(onClick = { cycleRepeatMode() }) {
                                            Icon(
                                                if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_ONE)
                                                    Icons.Default.RepeatOne else Icons.Default.Repeat,
                                                "ထပ်ဖွင့် • Repeat",
                                                tint = if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_OFF)
                                                    Color.LightGray else Color(0xFF8CB8FF)
                                            )
                                        }
                                    }
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        TextButton(onClick = {
                                            equalizerData = PlaybackService.snapshotEqualizer()
                                            showEqualizer = true
                                        }) {
                                            Icon(Icons.Default.Equalizer, null, tint = Color.White, modifier = Modifier.size(20.dp))
                                            Spacer(Modifier.width(4.dp))
                                            Text("အသံချိန် • Equalizer", color = Color.White)
                                        }
                                    }
                                    Text(
                                        listOfNotNull(
                                            if (shuffleEnabled) "ကျပန်း ဖွင့်" else "ကျပန်း ပိတ်",
                                            when (repeatMode) {
                                                androidx.media3.common.Player.REPEAT_MODE_ONE -> "တစ်ပုဒ် ထပ်"
                                                androidx.media3.common.Player.REPEAT_MODE_ALL -> "အားလုံး ထပ်"
                                                else -> "ထပ်ဖွင့် ပိတ်"
                                            },
                                            if (speed != 1f) "${speed}×" else null,
                                            if (sleepRemainingSeconds > 0)
                                                "ရပ်မည် " + mediaClock(sleepRemainingSeconds * 1000L) else null,
                                            if (queueUris.size > 1) "${currentQueueIndex + 1} of ${queueUris.size}" else null
                                        ).joinToString(" • "),
                                        color = Color(0xFFB9C4D4),
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                            }
                        if (kind == MediaKind.AUDIO && !inPip) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = {
                                if (volume > 0f) {
                                    lastAudibleVolume = volume; volume = 0f
                                } else {
                                    volume = lastAudibleVolume.coerceIn(0.1f, 1f)
                                }
                                mediaSettings.edit().putFloat("player_volume", volume).apply()
                                player?.volume = volume
                            }) {
                                Icon(
                                    if (volume == 0f) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                                    if (volume == 0f) "အသံဖွင့် • Unmute" else "အသံပိတ် • Mute", tint = Color.White
                                )
                            }
                            Slider(value = volume, onValueChange = { volume = it; if (it > 0f) lastAudibleVolume = it; mediaSettings.edit().putFloat("player_volume", it).apply(); player?.volume = it }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
                            Text("${(volume * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    }
                    MediaKind.IMAGE -> {
                        var scale by remember(uri) { mutableFloatStateOf(1f) }
                        var offsetX by remember(uri) { mutableFloatStateOf(0f) }
                        var offsetY by remember(uri) { mutableFloatStateOf(0f) }
                        var containerSize by remember(uri) { mutableStateOf(IntSize.Zero) }
                        // Sibling images for prev/next: the browser passes a
                        // same-kind queue (works for SAF/USB); otherwise fall
                        // back to listing the parent folder when reachable.
                        var siblings by remember(uri) {
                            mutableStateOf(listOf(Triple(uri, fileName, fileSize)))
                        }
                        var imageIndex by remember(uri) { mutableIntStateOf(0) }
                        var imageLoading by remember(uri) { mutableStateOf(true) }
                        var imageError by remember(uri) { mutableStateOf(false) }
                        var imageDimensions by remember(uri) { mutableStateOf<Pair<Int, Int>?>(null) }
                        var retryNonce by remember(uri) { mutableIntStateOf(0) }
                        LaunchedEffect(uri) {
                            val fromQueue = queue
                                .filter { mediaKind(it.second, null) == MediaKind.IMAGE }
                                .map { Triple(it.first, it.second, -1L) }
                            val found = if (fromQueue.any { it.first == uri }) fromQueue
                            else withContext(Dispatchers.IO) {
                                runCatching {
                                    DocumentFile.fromSingleUri(context, uri)?.parentFile?.listFiles()
                                        ?.filter { it.isFile && mediaKind(it.name ?: "", it.type) == MediaKind.IMAGE }
                                        ?.sortedBy { it.name?.lowercase() ?: "" }
                                        ?.map {
                                            Triple(
                                                it.uri, it.name ?: "Image",
                                                runCatching { it.length() }.getOrDefault(-1L)
                                            )
                                        }.orEmpty()
                                }.getOrDefault(emptyList())
                            }
                            if (found.size > 1 && found.any { it.first == uri }) {
                                siblings = found
                                imageIndex = found.indexOfFirst { it.first == uri }.coerceAtLeast(0)
                                queueNames.putAll(found.associate { it.first to it.second })
                            }
                        }
                        val currentImage = siblings.getOrNull(imageIndex) ?: Triple(uri, fileName, fileSize)
                        fun showImage(index: Int) {
                            val target = index.coerceIn(0, siblings.lastIndex)
                            if (target == imageIndex) return
                            imageIndex = target
                            scale = 1f; offsetX = 0f; offsetY = 0f
                            imageLoading = true; imageError = false; imageDimensions = null
                            // Keep the top-bar title on the image being viewed.
                            currentMediaUri = siblings[target].first
                        }
                        var swipeTotalX by remember(uri) { mutableFloatStateOf(0f) }
                        Box(
                            Modifier.fillMaxWidth().weight(1f)
                                .onSizeChanged { containerSize = it }
                                .pointerInput(currentImage.first) {
                                    detectTapGestures(onDoubleTap = { tap ->
                                        if (scale > 1.05f) {
                                            scale = 1f; offsetX = 0f; offsetY = 0f
                                        } else {
                                            val target = 2.5f
                                            scale = target
                                            // Keep the tapped point under the finger.
                                            offsetX = clampViewerOffset(
                                                (tap.x - containerSize.width / 2f) * (1f - target),
                                                target, containerSize.width
                                            )
                                            offsetY = clampViewerOffset(
                                                (tap.y - containerSize.height / 2f) * (1f - target),
                                                target, containerSize.height
                                            )
                                        }
                                    })
                                }
                                .pointerInput(currentImage.first) {
                                    detectTransformGestures { _, pan, zoomChange, _ ->
                                        scale = (scale * zoomChange).coerceIn(1f, 6f)
                                        offsetX = clampViewerOffset(offsetX + pan.x, scale, containerSize.width)
                                        offsetY = clampViewerOffset(offsetY + pan.y, scale, containerSize.height)
                                    }
                                }
                                // Swipe between images only while unzoomed, so
                                // it never fights pinch/pan.
                                .pointerInput(currentImage.first, scale <= 1.05f, siblings.size) {
                                    if (scale <= 1.05f && siblings.size > 1) {
                                        detectHorizontalDragGestures(
                                            onDragStart = { swipeTotalX = 0f },
                                            onHorizontalDrag = { _, dragAmount -> swipeTotalX += dragAmount },
                                            onDragEnd = {
                                                when {
                                                    swipeTotalX <= -90f -> showImage(imageIndex + 1)
                                                    swipeTotalX >= 90f -> showImage(imageIndex - 1)
                                                }
                                                swipeTotalX = 0f
                                            },
                                            onDragCancel = { swipeTotalX = 0f }
                                        )
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            key(currentImage.first, retryNonce) {
                                AsyncImage(
                                    model = coil.request.ImageRequest.Builder(context)
                                        .data(currentImage.first).crossfade(true).build(),
                                    contentDescription = currentImage.second,
                                    contentScale = ContentScale.Fit,
                                    onLoading = { imageLoading = true; imageError = false },
                                    onSuccess = { state ->
                                        imageLoading = false; imageError = false
                                        val drawable = state.result.drawable
                                        if (drawable.intrinsicWidth > 0 && drawable.intrinsicHeight > 0) {
                                            imageDimensions = drawable.intrinsicWidth to drawable.intrinsicHeight
                                        }
                                    },
                                    onError = { imageLoading = false; imageError = true },
                                    modifier = Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = scale; scaleY = scale
                                        translationX = offsetX; translationY = offsetY
                                    }
                                )
                            }
                            if (imageLoading && !imageError) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(color = Color.White)
                                    Spacer(Modifier.height(10.dp))
                                    Text("ပုံ ဖွင့်နေသည်… Loading image…", color = Color.LightGray,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            if (imageError) {
                                Column(
                                    Modifier.padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Default.BrokenImage, null,
                                        tint = Color(0xFF8CB8FF), modifier = Modifier.size(56.dp))
                                    Text("ပုံ ပြသ၍ မရပါ • This image cannot be displayed", color = Color.White,
                                        style = MaterialTheme.typography.titleMedium)
                                    Text("The file may be damaged or use a format this device cannot decode.",
                                        color = Color.LightGray, style = MaterialTheme.typography.bodySmall)
                                    Button(onClick = {
                                        imageError = false; imageLoading = true; retryNonce++
                                    }) { Text("ပြန်စမ်း • Try again") }
                                }
                            }
                        }
                        // Details: name, position in folder, size, dimensions.
                        Text(
                            buildString {
                                append(currentImage.second)
                                if (siblings.size > 1) append("  •  ${imageIndex + 1} of ${siblings.size}")
                                if (currentImage.third > 0L) append("  •  ${mediaFormatBytes(currentImage.third)}")
                                imageDimensions?.let { append("  •  ${it.first} × ${it.second}") }
                                if (scale > 1.05f) append("  •  ${(scale * 100).toInt()}%")
                            },
                            color = Color.LightGray, style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        )
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(onClick = { showImage(imageIndex - 1) },
                                enabled = imageIndex > 0) {
                                Icon(Icons.Default.ChevronLeft, null, tint = Color.White)
                                Text("အရင် • Previous", color = Color.White)
                            }
                            TextButton(onClick = { showImage(imageIndex + 1) },
                                enabled = imageIndex < siblings.lastIndex) {
                                Text("နောက် • Next", color = Color.White)
                                Icon(Icons.Default.ChevronRight, null, tint = Color.White)
                            }
                            TextButton(onClick = { scale = 1f; offsetX = 0f; offsetY = 0f },
                                enabled = scale > 1.05f) { Text("ပုံမှန် • Reset zoom", color = Color.White) }
                            TextButton(onClick = {
                                shareViewerFile(context, currentImage.first, currentImage.second, mime ?: "image/*")
                            }) {
                                Icon(Icons.Default.Share, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp)); Text("မျှဝေ • Share", color = Color.White)
                            }
                            TextButton(onClick = {
                                // System wallpaper picker (crop + home/lock choice).
                                runCatching {
                                    val attach = Intent(Intent.ACTION_ATTACH_DATA).apply {
                                        setDataAndType(currentImage.first, mime ?: "image/*")
                                        addCategory(Intent.CATEGORY_DEFAULT)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(
                                        Intent.createChooser(attach, "Set as wallpaper")
                                    )
                                }.onFailure {
                                    android.widget.Toast.makeText(
                                        context,
                                        "No wallpaper app found on this device.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }) {
                                Icon(Icons.Default.Wallpaper, null, tint = Color.White, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp)); Text("နောက်ခံပုံ • Wallpaper", color = Color.White)
                            }
                        }
                    }
                    MediaKind.PDF -> {
                        var pageIndex by remember(uri) { mutableIntStateOf(0) }
                        var pdfScale by remember(uri) { mutableFloatStateOf(1f) }
                        var pdfOffsetX by remember(uri) { mutableFloatStateOf(0f) }
                        var pdfOffsetY by remember(uri) { mutableFloatStateOf(0f) }
                        var pdfContainerSize by remember(uri) { mutableStateOf(IntSize.Zero) }
                        var pageJumpOpen by remember(uri) { mutableStateOf(false) }
                        var pdfRetryNonce by remember(uri) { mutableIntStateOf(0) }
                        // Loading and failure are distinct states: the first
                        // render shows a spinner (never the error screen),
                        // and later page turns keep the previous page visible
                        // under a small progress indicator.
                        val pdfState by produceState<PdfViewerState>(
                            initialValue = PdfViewerState.Loading, uri, pageIndex, pdfRetryNonce
                        ) {
                            if (value !is PdfViewerState.Ready) value = PdfViewerState.Loading
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
                                        ?: error("The file could not be opened.")
                                    descriptor.use {
                                        PdfRenderer(it).use { renderer ->
                                            if (renderer.pageCount == 0) {
                                                error("This PDF has no pages.")
                                            }
                                            val index = pageIndex.coerceIn(0, renderer.pageCount - 1)
                                            renderer.openPage(index).use { page ->
                                                val factor = minOf(2f, 2400f / maxOf(page.width, page.height).toFloat()).coerceAtLeast(0.5f)
                                                val bitmap = Bitmap.createBitmap(
                                                    (page.width * factor).toInt().coerceAtLeast(1),
                                                    (page.height * factor).toInt().coerceAtLeast(1),
                                                    Bitmap.Config.ARGB_8888
                                                )
                                                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                                PdfViewerState.Ready(bitmap, renderer.pageCount, index)
                                            }
                                        }
                                    }
                                }.getOrElse { failure ->
                                    PdfViewerState.Failed(
                                        failure.message?.takeIf { it.isNotBlank() }
                                            ?: "The file may be encrypted, damaged, or unavailable."
                                    )
                                }
                            }
                        }
                        val rendered = pdfState as? PdfViewerState.Ready
                        DisposableEffect(rendered?.bitmap) {
                            val pageBitmap = rendered?.bitmap
                            onDispose { pageBitmap?.takeIf { !it.isRecycled }?.recycle() }
                        }
                        fun goToPage(index: Int, pageCount: Int) {
                            pageIndex = index.coerceIn(0, (pageCount - 1).coerceAtLeast(0))
                            pdfScale = 1f; pdfOffsetX = 0f; pdfOffsetY = 0f
                        }
                        when (val state = pdfState) {
                            is PdfViewerState.Loading -> {
                                Column(
                                    Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    CircularProgressIndicator(color = Color.White)
                                    Spacer(Modifier.height(12.dp))
                                    Text("PDF ဖွင့်နေသည်… Loading PDF…", color = Color.LightGray,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            is PdfViewerState.Failed -> {
                                Column(
                                    Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(Icons.Default.PictureAsPdf, null,
                                        tint = Color(0xFF8CB8FF), modifier = Modifier.size(56.dp))
                                    Spacer(Modifier.height(12.dp))
                                    Text("PDF ပြသ၍ မရပါ • PDF cannot be rendered", color = Color.White,
                                        style = MaterialTheme.typography.titleMedium)
                                    Text(state.message, color = Color.LightGray,
                                        style = MaterialTheme.typography.bodySmall)
                                    Spacer(Modifier.height(12.dp))
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = { pdfRetryNonce++ }) { Text("ပြန်စမ်း • Try again") }
                                        OutlinedButton(onClick = {
                                            shareViewerFile(context, uri, fileName, mime ?: "application/pdf")
                                        }) {
                                            Icon(Icons.Default.Share, null, modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp)); Text("မျှဝေ • Share PDF")
                                        }
                                    }
                                }
                            }
                            is PdfViewerState.Ready -> {
                                val pageTurnLoading = state.page != pageIndex
                                Box(
                                    Modifier.fillMaxWidth().weight(1f)
                                        .onSizeChanged { pdfContainerSize = it }
                                        .pointerInput(uri, pageIndex) {
                                            detectTransformGestures { _, pan, zoomChange, _ ->
                                                pdfScale = (pdfScale * zoomChange).coerceIn(1f, 5f)
                                                pdfOffsetX = clampViewerOffset(
                                                    pdfOffsetX + pan.x, pdfScale, pdfContainerSize.width)
                                                pdfOffsetY = clampViewerOffset(
                                                    pdfOffsetY + pan.y, pdfScale, pdfContainerSize.height)
                                            }
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Image(
                                        state.bitmap.asImageBitmap(),
                                        contentDescription = "PDF page ${state.page + 1}",
                                        contentScale = ContentScale.Fit,
                                        modifier = Modifier.fillMaxSize().graphicsLayer {
                                            scaleX = pdfScale; scaleY = pdfScale
                                            translationX = pdfOffsetX; translationY = pdfOffsetY
                                        }
                                    )
                                    if (pageTurnLoading) {
                                        CircularProgressIndicator(color = Color.White)
                                    }
                                }
                                Row(
                                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TextButton(
                                        onClick = { goToPage(pageIndex - 1, state.pageCount) },
                                        enabled = pageIndex > 0
                                    ) { Text("အရင် • Previous", color = Color.White) }
                                    // Tap the indicator to jump to a page.
                                    TextButton(onClick = { pageJumpOpen = true }) {
                                        Text("${pageIndex + 1} / ${state.pageCount}", color = Color.White)
                                    }
                                    TextButton(
                                        onClick = { goToPage(pageIndex + 1, state.pageCount) },
                                        enabled = pageIndex < state.pageCount - 1
                                    ) { Text("နောက် • Next", color = Color.White) }
                                    TextButton(onClick = {
                                        pdfScale = 1f; pdfOffsetX = 0f; pdfOffsetY = 0f
                                    }) { Text("ကိုက် • Fit", color = Color.White) }
                                    IconButton(onClick = {
                                        shareViewerFile(context, uri, fileName, mime ?: "application/pdf")
                                    }) {
                                        Icon(Icons.Default.Share, "Share PDF", tint = Color.White)
                                    }
                                }
                                if (pageJumpOpen) {
                                    var jumpText by remember(uri, pageIndex) {
                                        mutableStateOf((pageIndex + 1).toString())
                                    }
                                    val jumpTarget = jumpText.toIntOrNull()
                                    val jumpValid = jumpTarget != null &&
                                        jumpTarget in 1..state.pageCount
                                    AlertDialog(
                                        onDismissRequest = { pageJumpOpen = false },
                                        title = { Text("စာမျက်နှာ သွား • Go to page") },
                                        text = {
                                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                                OutlinedTextField(
                                                    value = jumpText,
                                                    onValueChange = { input ->
                                                        jumpText = input.filter { it.isDigit() }.take(6)
                                                    },
                                                    label = { Text("စာမျက်နှာ နံပါတ် • Page") },
                                                    singleLine = true,
                                                    isError = jumpText.isNotEmpty() && !jumpValid,
                                                    supportingText = {
                                                        Text(
                                                            if (jumpText.isNotEmpty() && !jumpValid)
                                                                "Enter a page between 1 and ${state.pageCount}."
                                                            else "This PDF has ${state.pageCount} pages."
                                                        )
                                                    },
                                                    keyboardOptions = KeyboardOptions(
                                                        keyboardType = KeyboardType.Number
                                                    ),
                                                    modifier = Modifier.fillMaxWidth()
                                                )
                                            }
                                        },
                                        confirmButton = {
                                            TextButton(
                                                enabled = jumpValid,
                                                onClick = {
                                                    pageJumpOpen = false
                                                    jumpTarget?.let { goToPage(it - 1, state.pageCount) }
                                                }
                                            ) { Text("သွား • Go") }
                                        },
                                        dismissButton = {
                                            TextButton(onClick = { pageJumpOpen = false }) {
                                                Text("Cancel")
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                    MediaKind.TEXT -> {
                        // Fallback only: MainActivity routes editable text to
                        // the editor before MediaCenter, so this branch is
                        // reached only by a direct MediaCenter call. It opens
                        // the same editor (closing it closes the viewer), so
                        // there is never a second, read-only text view.
                        TextEditorScreen(
                            uri = uri,
                            displayName = fileName,
                            onClose = onClose,
                            fileSize = fileSize,
                            mimeType = mime
                        )
                        // Keep the viewer column layout valid behind the
                        // editor's own full-screen dialog.
                        Box(Modifier.fillMaxWidth().weight(1f))
                    }
                    MediaKind.ARCHIVE -> {
                        val archiveState by produceState<ArchiveViewerState>(
                            initialValue = ArchiveViewerState.Loading, uri
                        ) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    val input = context.contentResolver.openInputStream(uri)
                                        ?: error("Cannot open archive.")
                                    input.use { stream ->
                                        ZipInputStream(stream).use { zip ->
                                            val entries = mutableListOf<ArchiveEntryInfo>()
                                            var truncated = false
                                            var totalBytes = 0L
                                            var knownSizes = 0
                                            var entry = zip.nextEntry
                                            while (entry != null) {
                                                if (entries.size >= 5000) {
                                                    truncated = true
                                                    break
                                                }
                                                // ZipInputStream size is -1 when the
                                                // writer used data descriptors; only
                                                // show/count sizes that are known.
                                                if (!entry.isDirectory && entry.size >= 0L) {
                                                    totalBytes += entry.size
                                                    knownSizes++
                                                }
                                                entries.add(
                                                    ArchiveEntryInfo(
                                                        entry.name,
                                                        entry.isDirectory,
                                                        entry.size
                                                    )
                                                )
                                                entry = zip.nextEntry
                                            }
                                            ArchiveViewerState.Ready(
                                                entries, truncated, totalBytes, knownSizes
                                            )
                                        }
                                    }
                                }.getOrElse { failure ->
                                    ArchiveViewerState.Failed(
                                        failure.message?.takeIf { it.isNotBlank() }
                                            ?: "The archive may be damaged or use an unsupported format."
                                    )
                                }
                            }
                        }
                        var extracting by remember(uri) { mutableStateOf(false) }
                        val extractScope = rememberCoroutineScope()
                        // The viewer has no current-folder context, so the
                        // user picks the destination; extraction itself is
                        // the same zip-slip-safe path as "Extract ZIP here".
                        val extractPicker = rememberLauncherForActivityResult(
                            ActivityResultContracts.OpenDocumentTree()
                        ) { treeUri ->
                            if (treeUri != null && !extracting) {
                                extracting = true
                                extractScope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val destination = DocumentFile.fromTreeUri(context, treeUri)
                                                ?: error("Choose a destination folder.")
                                            val document = DocumentFile.fromSingleUri(context, uri)
                                                ?: error("Cannot open archive.")
                                            ZipArchiveOperations.extract(
                                                context,
                                                BrowserItem(document, false, fileSize, 0L, mime),
                                                destination,
                                                displayName = fileName
                                            )
                                        }
                                    }
                                    extracting = false
                                    android.widget.Toast.makeText(
                                        context,
                                        result.fold(
                                            { count ->
                                                "Extracted $count entries into a new folder in the place you chose."
                                            },
                                            { failure ->
                                                "ZIP extraction failed: ${failure.message ?: "unknown error"}"
                                            }
                                        ),
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }
                            }
                        }
                        when (val state = archiveState) {
                            is ArchiveViewerState.Loading -> {
                                Column(
                                    Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    CircularProgressIndicator(color = Color.White)
                                    Spacer(Modifier.height(12.dp))
                                    Text("ဖိုင်ထုပ် ဖတ်နေသည်… Reading archive…", color = Color.LightGray,
                                        style = MaterialTheme.typography.labelMedium)
                                }
                            }
                            is ArchiveViewerState.Failed -> {
                                Column(
                                    Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                                    verticalArrangement = Arrangement.Center,
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    Icon(Icons.Default.FolderZip, null,
                                        tint = Color(0xFF8CB8FF), modifier = Modifier.size(56.dp))
                                    Spacer(Modifier.height(12.dp))
                                    Text("ဖိုင်ထုပ် ဖတ်၍ မရပါ • Archive cannot be read", color = Color.White,
                                        style = MaterialTheme.typography.titleMedium)
                                    Text(state.message, color = Color.LightGray,
                                        style = MaterialTheme.typography.bodySmall)
                                }
                            }
                            is ArchiveViewerState.Ready -> {
                                Row(
                                    Modifier.fillMaxWidth()
                                        .background(Color(0xFF111827))
                                        .padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "${state.entries.size} ခု • entries" +
                                                if (state.truncated) " (first 5,000 shown)" else "",
                                            color = Color.White,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                        Text(
                                            if (state.knownSizes > 0)
                                                "${mediaFormatBytes(state.totalBytes)} uncompressed" +
                                                    if (state.knownSizes < state.entries.count { !it.isDirectory })
                                                        " (known sizes only)" else ""
                                            else "Entry sizes are not stored in this archive",
                                            color = Color.LightGray,
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                    }
                                    Button(
                                        onClick = { extractPicker.launch(null) },
                                        enabled = !extracting && state.entries.isNotEmpty()
                                    ) {
                                        if (extracting) {
                                            CircularProgressIndicator(
                                                Modifier.size(16.dp), strokeWidth = 2.dp,
                                                color = Color.White
                                            )
                                            Spacer(Modifier.width(6.dp))
                                            Text("ထုတ်နေသည်… Extracting…")
                                        } else {
                                            Icon(Icons.Default.Unarchive, null,
                                                modifier = Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("ထုတ် • Extract")
                                        }
                                    }
                                }
                                if (state.truncated) {
                                    Text(
                                        "This archive has more than 5,000 entries. " +
                                            "Only the first 5,000 are listed here; " +
                                            "Extract still processes the whole archive.",
                                        color = Color(0xFFFFD28C),
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.fillMaxWidth()
                                            .background(Color(0xFF2A2113))
                                            .padding(horizontal = 14.dp, vertical = 8.dp)
                                    )
                                }
                                if (state.entries.isEmpty()) {
                                    Column(
                                        Modifier.fillMaxWidth().weight(1f).padding(24.dp),
                                        verticalArrangement = Arrangement.Center,
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(Icons.Default.FolderZip, null,
                                            tint = Color(0xFF8CB8FF), modifier = Modifier.size(48.dp))
                                        Spacer(Modifier.height(10.dp))
                                        Text("ဖိုင်ထုပ် အလွတ် • This archive is empty", color = Color.White,
                                            style = MaterialTheme.typography.titleMedium)
                                    }
                                } else {
                                    LazyColumn(
                                        Modifier.fillMaxWidth().weight(1f)
                                            .padding(horizontal = 8.dp)
                                    ) {
                                        itemsIndexed(
                                            state.entries,
                                            key = { index, entry -> "$index:${entry.name}" }
                                        ) { _, entry ->
                                            Row(
                                                Modifier.fillMaxWidth()
                                                    .padding(horizontal = 8.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (entry.isDirectory) {
                                                    Icon(Icons.Default.Folder, null,
                                                        tint = Color(0xFF6FB1F5),
                                                        modifier = Modifier.size(30.dp))
                                                } else {
                                                    ProFileIcon(
                                                        fileName = entry.name.substringAfterLast('/'),
                                                        size = 30.dp
                                                    )
                                                }
                                                Spacer(Modifier.width(10.dp))
                                                Column(Modifier.weight(1f)) {
                                                    Text(
                                                        entry.name,
                                                        color = Color.White,
                                                        style = MaterialTheme.typography.bodySmall,
                                                        maxLines = 2,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                    Text(
                                                        when {
                                                            entry.isDirectory -> "ဖိုင်တွဲ • Folder"
                                                            entry.size >= 0L -> mediaFormatBytes(entry.size)
                                                            else -> "အရွယ်အစား မသိ • Size unknown"
                                                        },
                                                        color = Color.LightGray,
                                                        style = MaterialTheme.typography.labelSmall
                                                    )
                                                }
                                            }
                                            HorizontalDivider(
                                                color = Color.White.copy(alpha = 0.08f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    MediaKind.OTHER -> {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Description, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(72.dp))
                            Spacer(Modifier.height(16.dp))
                            Text(fileName, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(mime ?: "အမျိုးအစား မသိ • Unknown type", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.height(20.dp))
                            Button(onClick = {
                                runCatching {
                                    val viewIntent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime ?: "*/*")
                                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    context.startActivity(Intent.createChooser(viewIntent, "Open document with"))
                                }.onFailure {
                                    android.widget.Toast.makeText(context, "No compatible app found to open this file.", android.widget.Toast.LENGTH_LONG).show()
                                }
                            }) {
                                Icon(Icons.Default.OpenInNew, null)
                                Spacer(Modifier.width(8.dp))
                                Text("အခြား app ဖြင့် ဖွင့် • Open with another app")
                            }
                            Text("မူရင်းဖိုင် မပြောင်းပါ • Your original file will not be modified.", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
      }
    }
}

private fun mediaClock(ms: Long): String {
    val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0L) String.format(java.util.Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(java.util.Locale.getDefault(), "%02d:%02d", minutes, seconds)
}

private fun mediaFormatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024.0 && index < units.lastIndex)
    return java.text.DecimalFormat("#,##0.##").format(value) + " " + units[index]
}


private fun formatCaptureTimestamp(positionMs: Long): String {
    val totalSeconds = (positionMs / 1000L).coerceAtLeast(0L)
    val hours = totalSeconds / 3600L
    val minutes = (totalSeconds % 3600L) / 60L
    val seconds = totalSeconds % 60L
    return if (hours > 0) String.format(java.util.Locale.US, "%d:%02d:%02d", hours, minutes, seconds)
    else String.format(java.util.Locale.US, "%02d:%02d", minutes, seconds)
}

private fun saveCapturedFrame(
    context: Context,
    frame: Bitmap,
    videoName: String,
    positionMs: Long,
    format: String,
    quality: Int
): String {
    val extension = when (format) { "PNG" -> "png"; "WebP" -> "webp"; else -> "jpg" }
    val mime = when (format) { "PNG" -> "image/png"; "WebP" -> "image/webp"; else -> "image/jpeg" }
    val compressFormat = when (format) {
        "PNG" -> Bitmap.CompressFormat.PNG
        "WebP" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) Bitmap.CompressFormat.WEBP_LOSSY
            else @Suppress("DEPRECATION") Bitmap.CompressFormat.WEBP
        else -> Bitmap.CompressFormat.JPEG
    }
    val baseName = videoName.substringBeforeLast('.').ifBlank { "video" }
        .replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").trim('_').ifBlank { "video" }
    val stamp = formatCaptureTimestamp(positionMs).replace(':', '-')
    val unique = System.currentTimeMillis() % 100000L
    val displayName = baseName + "_" + stamp + "_" + unique + "." + extension
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, displayName)
        put(MediaStore.Images.Media.MIME_TYPE, mime)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            put(MediaStore.Images.Media.RELATIVE_PATH, ExportFolders.relativePath(ExportFolders.FRAME_CAPTURES))
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
    }
    val output = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: error("Could not create the photo. Check storage space and try again.")
    try {
        context.contentResolver.openOutputStream(output)?.use { stream ->
            check(frame.compress(compressFormat, if (format == "PNG") 100 else quality, stream)) {
                "Could not save the captured frame."
            }
        } ?: error("Could not open the photo for writing.")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val published = context.contentResolver.update(output, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
            // 0 rows = still pending/invisible; the catch below deletes
            // the orphan row and rethrows instead of reporting success.
            if (published <= 0) error("Could not publish the captured frame. Please try again.")
        }
        return displayName
    } catch (failure: Throwable) {
        runCatching { context.contentResolver.delete(output, null, null) }
        throw failure
    }
}
