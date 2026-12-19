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
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontFamily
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

private data class AudioTrackMetadata(val title: String?, val artist: String?, val album: String?, val artwork: Bitmap?, val artworkBytes: ByteArray?)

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
        mime?.startsWith("video/") == true || ext in setOf("mp4","m4v","mov","3gp","webm","mkv","ts","mpeg","mpg","avi","flv","wmv") -> MediaKind.VIDEO
        mime?.startsWith("audio/") == true || ext in setOf("mp3","m4a","aac","ogg","opus","wav","flac","amr","mid","midi","wma") -> MediaKind.AUDIO
        mime?.startsWith("image/") == true || ext in setOf("jpg","jpeg","png","webp","gif","bmp","heic","heif","avif","svg","tif","tiff") -> MediaKind.IMAGE
        mime == "application/pdf" || ext == "pdf" -> MediaKind.PDF
        ext in setOf("txt","md","log","json","xml","html","htm","css","js","kt","java","py","csv","srt","vtt","ini","yaml","yml") -> MediaKind.TEXT
        ext in setOf("zip","cbz") -> MediaKind.ARCHIVE
        else -> MediaKind.OTHER
    }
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

@androidx.media3.common.util.UnstableApi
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
    var fitMode by remember(uri) { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var rotationDegrees by remember(uri) { mutableIntStateOf(0) }
    var orientationLocked by remember(uri) { mutableStateOf(false) }
    var controlsLocked by remember(uri) { mutableStateOf(false) }
    var playlistMenu by remember(uri) { mutableStateOf(false) }
    var draggingSeek by remember(uri) { mutableStateOf(false) }
    var seekPreviewPosition by remember(uri) { mutableLongStateOf(0L) }
    var seekDragOffset by remember(uri) { mutableFloatStateOf(0f) }
    var sleepMinutes by remember(uri) { mutableIntStateOf(0) }
    var sleepRemaining by remember(uri) { mutableIntStateOf(0) }
    var sleepMenu by remember(uri) { mutableStateOf(false) }
    var gestureHint by remember(uri) { mutableStateOf("") }
    var inPip by remember(uri) { mutableStateOf(false) }
    var showEqualizer by remember(uri) { mutableStateOf(false) }
    var equalizerData by remember(uri) { mutableStateOf<EqualizerSnapshot?>(null) }
    var equalizerPresetMenu by remember(uri) { mutableStateOf(false) }
    var externalSubtitleName by remember(uri) { mutableStateOf<String?>(null) }
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    var shuffleEnabled by remember(uri) { mutableStateOf(mediaSettings.getBoolean("shuffle_enabled", false)) }
    var repeatMode by remember(uri) { mutableIntStateOf(mediaSettings.getInt("repeat_mode", androidx.media3.common.Player.REPEAT_MODE_OFF).coerceIn(androidx.media3.common.Player.REPEAT_MODE_OFF, androidx.media3.common.Player.REPEAT_MODE_ONE)) }
    var audioIsPlaying by remember(uri) { mutableStateOf(false) }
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
    val resumeKey = remember(uri) { "position:" + uri.toString() }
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
    val queueUris = remember(uri, kind) { mutableStateListOf<android.net.Uri>().apply { addAll(playlist) } }
    val startIndex = queueUris.indexOf(uri).coerceAtLeast(0)

    val sessionToken = remember(context) {
        SessionToken(context, ComponentName(context, PlaybackService::class.java))
    }
    var player by remember { mutableStateOf<MediaController?>(null) }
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
                else -> context.contentResolver.getType(subtitleUri) ?: "application/x-subrip"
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
            }
        }
    }
    DisposableEffect(player) {
        val controller = player
        if (controller == null) return@DisposableEffect onDispose { }
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                playbackError = "This file could not be played. It may use a format this device does not support."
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
    LaunchedEffect(player, speed, shuffleEnabled, repeatMode, volume) {
        player?.let { controller ->
            controller.setPlaybackSpeed(speed)
            controller.volume = volume
            controller.shuffleModeEnabled = shuffleEnabled
            controller.repeatMode = repeatMode
        }
    }

    val currentItemKey = remember(uri) { "current-item:" + uri.toString() }
    fun savePlaybackState(controller: MediaController?) {
        if (controller == null || controller.currentMediaItem == null) return
        val currentUri = controller.currentMediaItem?.localConfiguration?.uri ?: return
        val position = controller.currentPosition.coerceAtLeast(0L)
        prefs.edit()
            .putString(currentItemKey, currentUri.toString())
            .putLong("position:" + currentUri.toString(), position)
            .apply()
        context.getSharedPreferences("media_history", Context.MODE_PRIVATE).edit()
            .putLong("watched:" + currentUri.toString(), System.currentTimeMillis())
            .apply()
    }

    LaunchedEffect(player, uri, kind) {
        val controller = player ?: return@LaunchedEffect
        if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
            // Reopening the item that is already loaded (e.g. from the
            // mini-player bar) must not restart it or lose the queue.
            if (controller.currentMediaItem?.localConfiguration?.uri == uri && controller.mediaItemCount > 0) {
                controller.playWhenReady = true
                return@LaunchedEffect
            }
            val savedUri = prefs.getString(currentItemKey, null)?.let { android.net.Uri.parse(it) }
            val resumeIndex = savedUri?.let { saved -> queueUris.indexOf(saved) }
                ?.takeIf { it >= 0 } ?: startIndex
            val resumeUri = queueUris.getOrNull(resumeIndex) ?: uri
            val resumePosition = prefs.getLong("position:" + resumeUri.toString(), 0L)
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
    LaunchedEffect(player, currentItemKey) {
        val controller = player ?: return@LaunchedEffect
        while (true) {
            kotlinx.coroutines.delay(5_000)
            savePlaybackState(controller)
        }
    }
    LaunchedEffect(sleepMinutes) {
        if (sleepMinutes > 0) {
            sleepRemaining = sleepMinutes
            while (sleepRemaining > 0) { kotlinx.coroutines.delay(60_000); sleepRemaining-- }
            player?.pause()
            sleepMinutes = 0
            sleepRemaining = 0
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
                currentAudioUri = player?.currentMediaItem?.localConfiguration?.uri ?: uri
                audioTitle = player?.currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: queueNames[currentAudioUri]?.substringBeforeLast(".") ?: fileName.substringBeforeLast(".")
                kotlinx.coroutines.delay(500)
            }
        }
    }

    // Read each active track's embedded metadata and artwork off the main thread.
    val trackMetadata by produceState<AudioTrackMetadata?>(null, currentAudioUri, kind) {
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
                    AudioTrackMetadata(title, artist, album, artwork, artworkBytes)
                } finally {
                    retriever.release()
                }
            }.getOrNull()
        }
    }
    LaunchedEffect(trackMetadata, currentAudioUri, player) {
        val metadata = trackMetadata
        audioArtist = metadata?.artist?.takeIf { it.isNotBlank() } ?: ""
        audioAlbum = metadata?.album.orEmpty()
        metadata?.title?.takeIf { it.isNotBlank() }?.let { audioTitle = it }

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
                    metadata?.artworkBytes?.let {
                        setArtworkData(it, androidx.media3.common.MediaMetadata.PICTURE_TYPE_FRONT_COVER)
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
            title = { Text("Audio Equalizer") },
            text = {
                val info = equalizerData
                if (info == null) {
                    Text("Equalizer is not available on this device or audio session.")
                } else {
                    Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState())) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                            Text(if (info.enabled) "Enabled" else "Disabled")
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
                                        selected = false,
                                        onClick = {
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
                                    Text("${level / 100} dB", style = MaterialTheme.typography.labelMedium)
                                }
                                Slider(
                                    value = level.toFloat(),
                                    onValueChange = { value ->
                                        PlaybackService.setEqualizerBand(index, value.toInt())
                                        equalizerData = equalizerData?.copy(bandLevels = equalizerData!!.bandLevels.toMutableList().also { it[index] = value.toInt() })
                                    },
                                    valueRange = info.minLevel.toFloat()..info.maxLevel.toFloat(),
                                    enabled = info.enabled
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showEqualizer = false }) { Text("Done") } }
        )
      }
    }
    // Frame capture export dialog: preview + format + quality, saved to
    // Pictures/Pro File Manager/Frame Captures (Exports hub + Gallery).
    capturedFrame?.let { frame ->
        MaterialTheme(colorScheme = PlayerDarkScheme) {
            AlertDialog(
                onDismissRequest = {
                    if (!captureSaving) {
                        capturedFrame = null
                        frame.recycle()
                        if (captureWasPlaying) player?.play()
                    }
                },
                title = { Text("Save frame as photo") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Image(
                            bitmap = frame.asImageBitmap(),
                            contentDescription = "Captured frame preview",
                            contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                            modifier = Modifier.fillMaxWidth().heightIn(max = 240.dp)
                        )
                        Text(
                            "Frame at " + formatCaptureTimestamp(capturedPositionMs) + " • " + frame.width + " × " + frame.height,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text("Photo format", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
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
                            Text("Quality", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf(95 to "High", 85 to "Medium", 70 to "Small file").forEach { (quality, label) ->
                                    FilterChip(
                                        selected = captureQuality == quality,
                                        onClick = { captureQuality = quality },
                                        label = { Text(label) },
                                        enabled = !captureSaving
                                    )
                                }
                            }
                        } else {
                            Text("PNG is lossless — larger file, exact quality.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Text(
                            "Saved to Exports • Frame Captures (Pictures / Pro File Manager / Frame Captures) and your Gallery.",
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
                            frame.recycle()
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
                    }) { Text(if (captureSaving) "Saving…" else "Save photo") }
                },
                dismissButton = {
                    TextButton(enabled = !captureSaving, onClick = {
                        capturedFrame = null
                        frame.recycle()
                        if (captureWasPlaying) player?.play()
                    }) { Text("Cancel") }
                }
            )
        }
    }


    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
      MaterialTheme(colorScheme = PlayerDarkScheme) {
        Surface(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), color = Color(0xFF080B12)) {
            Column(Modifier.fillMaxSize()) {
                if ((!isLandscape || kind != MediaKind.VIDEO) && !inPip) {
                Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                    Column(Modifier.widthIn(min = 140.dp, max = 260.dp)) {
                        Text(fileName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${kind.name} • ${mediaFormatBytes(fileSize)}", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                    if (kind == MediaKind.VIDEO) {
                        IconButton(onClick = {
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
                                                retriever.getFrameAtTime(capturePositionMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                                                    ?: retriever.getFrameAtTime(capturePositionMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                                                    ?: error("This frame could not be captured. Try pausing on a clearer moment.")
                                            } finally {
                                                retriever.release()
                                            }
                                        }
                                    }
                                    frameCaptureBusy = false
                                    result.onSuccess { frame ->
                                        capturedFrame?.recycle()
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
                            else Icon(Icons.Default.PhotoCamera, "Capture frame as photo", tint = Color.White)
                        }
                        Text("Frame", color = Color.White, style = MaterialTheme.typography.labelMedium)
                        IconButton(onClick = { controlsLocked = !controlsLocked }) {
                            Icon(if (controlsLocked) Icons.Default.Lock else Icons.Default.LockOpen, if (controlsLocked) "Unlock controls" else "Lock controls", tint = Color.White)
                        }
                        IconButton(onClick = { rotationDegrees = (rotationDegrees + 90) % 360 }) {
                            Icon(Icons.Default.ScreenRotation, "Rotate video", tint = Color.White)
                        }
                        IconButton(onClick = {
                            orientationLocked = !orientationLocked
                            activity?.requestedOrientation = if (orientationLocked) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        }) { Icon(if (orientationLocked) Icons.Default.Lock else Icons.Default.ScreenLockRotation, "Lock orientation", tint = Color.White) }
                    }
                    if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
                        val hasAudioTracks = player?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_AUDIO && it.isSupported } == true
                        if (hasAudioTracks) {
                            IconButton(onClick = {
                                player?.let { controller ->
                                    runCatching { TrackSelectionDialogBuilder(context, "Audio track", controller, C.TRACK_TYPE_AUDIO).build().show() }
                                }
                            }) { Icon(Icons.Default.Audiotrack, "Select audio track", tint = Color.White) }
                        }
                        if (kind == MediaKind.VIDEO) {
                            val hasTextTracks = player?.currentTracks?.groups?.any { it.type == C.TRACK_TYPE_TEXT && it.isSupported } == true
                            IconButton(onClick = { externalSubtitlePicker.launch(arrayOf("text/*", "application/*")) }) {
                                Icon(Icons.Default.Subtitles, "Load external subtitle", tint = Color.White)
                            }
                            if (hasTextTracks) {
                                IconButton(onClick = {
                                    player?.let { controller ->
                                        runCatching { TrackSelectionDialogBuilder(context, "Subtitle track", controller, C.TRACK_TYPE_TEXT).build().show() }
                                    }
                                }) { Icon(Icons.Default.ClosedCaption, "Choose subtitle track", tint = Color.White) }
                            }
                        }
                    }
                    if (kind == MediaKind.VIDEO && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        TextButton(onClick = {
                            runCatching {
                                activity?.enterPictureInPictureMode(pipParams())
                            }
                        }) { Text("PiP", color = Color.White) }
                    }
                    if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
                        TextButton(onClick = { playlistMenu = true }) {
                            Icon(Icons.Default.QueueMusic, null, tint = Color.White, modifier = Modifier.size(20.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("Queue " + queueUris.size, color = Color.White, maxLines = 1, softWrap = false)
                        }
                        if (playlistMenu) {
                            AlertDialog(
                                onDismissRequest = { playlistMenu = false },
                                title = { Text("Queue • " + queueUris.size) },
                                text = {
                                    LazyColumn(Modifier.heightIn(max = 440.dp)) {
                                        itemsIndexed(queueUris, key = { _, itemUri -> itemUri.toString() }) { index, itemUri ->
                                            val isCurrent = index == (player?.currentMediaItemIndex ?: -1)
                                            Row(
                                                Modifier.fillMaxWidth().padding(vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                if (isCurrent) {
                                                    Icon(Icons.Default.PlayArrow, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                                } else {
                                                    Spacer(Modifier.width(20.dp))
                                                }
                                                Text(
                                                    queueNames[itemUri] ?: if (kind == MediaKind.AUDIO) "Track " + (index + 1) else "Video " + (index + 1),
                                                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isCurrent) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                                                )
                                                IconButton(onClick = { player?.seekTo(index, 0L); player?.play(); playlistMenu = false }) {
                                                    Icon(Icons.Default.PlayCircle, "Play")
                                                }
                                                IconButton(
                                                    enabled = index > 0,
                                                    onClick = {
                                                        player?.moveMediaItem(index, index - 1)
                                                        val moved = queueUris.removeAt(index)
                                                        queueUris.add(index - 1, moved)
                                                    }
                                                ) { Icon(Icons.Default.KeyboardArrowUp, "Move up") }
                                                IconButton(
                                                    enabled = index < queueUris.lastIndex,
                                                    onClick = {
                                                        player?.moveMediaItem(index, index + 1)
                                                        val moved = queueUris.removeAt(index)
                                                        queueUris.add(index + 1, moved)
                                                    }
                                                ) { Icon(Icons.Default.KeyboardArrowDown, "Move down") }
                                                IconButton(
                                                    enabled = queueUris.size > 1 && !isCurrent,
                                                    onClick = {
                                                        player?.removeMediaItem(index)
                                                        queueUris.removeAt(index)
                                                    }
                                                ) { Icon(Icons.Default.Close, "Remove from queue") }
                                            }
                                        }
                                    }
                                },
                                confirmButton = { TextButton(onClick = { playlistMenu = false }) { Text("Done") } }
                            )
                        }
                        Box {
                            TextButton(onClick = { sleepMenu = true }) { Text(if (sleepRemaining > 0) "Sleep " + sleepRemaining + "m" else "Timer", color = Color.White, maxLines = 1, softWrap = false) }
                            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                                listOf(0, 15, 30, 45, 60, 90).forEach { minutes ->
                                    DropdownMenuItem(text = { Text(if (minutes == 0) "Cancel timer" else minutes.toString() + " minutes") }, onClick = { sleepMinutes = minutes; if (minutes == 0) sleepRemaining = 0; sleepMenu = false })
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { speedMenu = true }) { Text("${speed}×", color = Color.White, maxLines = 1, softWrap = false) }
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { value ->
                                    DropdownMenuItem(text = { Text("${value}×") }, onClick = {
                                        speed = value; mediaSettings.edit().putFloat("playback_speed", value).apply(); player?.setPlaybackSpeed(value); speedMenu = false
                                    })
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
                                    useController = !controlsLocked && !inPip
                                    controllerShowTimeoutMs = 3000
                                    controllerHideOnTouch = true
                                    setShowSubtitleButton(true)
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                                    setKeepContentOnPlayerReset(true)
                                    resizeMode = fitMode
                                    keepScreenOn = true
                                }
                            }, update = { it.player = player; it.resizeMode = fitMode; it.useController = !controlsLocked && !inPip; it.setShowSubtitleButton(true) }, modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotationDegrees.toFloat() })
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
                                        Text("Unable to play this video", color = Color.White, style = MaterialTheme.typography.titleMedium)
                                        Text(errorText, color = Color(0xFFD1D5DB), style = MaterialTheme.typography.bodySmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(onClick = { playbackError = null; player?.prepare(); player?.play() }) { Text("Retry") }
                                            TextButton(onClick = onClose) { Text("Close") }
                                        }
                                    }
                                }
                            }
                            if (isLandscape) {
                                IconButton(onClick = onClose, modifier = Modifier.align(Alignment.TopStart).padding(8.dp).background(Color.Black.copy(alpha = 0.45f), MaterialTheme.shapes.extraLarge)) {
                                    Icon(Icons.Default.Close, "Close player", tint = Color.White)
                                }
                            }
                            if (!controlsLocked && !inPip) {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.SpaceBetween) {
                                Box(Modifier.fillMaxHeight().fillMaxWidth(0.22f).pointerInput(uri) {
                                    detectVerticalDragGestures { change, dragAmount ->
                                        change.consume()
                                        brightness = (brightness - dragAmount / 900f).coerceIn(0.05f, 1f)
                                        activity?.window?.attributes = activity.window.attributes.apply { screenBrightness = brightness }
                                        gestureHint = "Brightness " + (brightness * 100).toInt() + "%"
                                    }
                                })
                                Box(Modifier.fillMaxHeight().weight(1f).pointerInput(uri, player) {
                                    detectTapGestures(
                                        onTap = {
                                            player?.let { if (it.isPlaying) it.pause() else it.play() }
                                        },
                                        onDoubleTap = { offset ->
                                            player?.let { controller ->
                                                val delta = if (offset.x < size.width / 2) -10_000L else 10_000L
                                                controller.seekTo(
                                                    (controller.currentPosition + delta)
                                                        .coerceIn(0L, controller.duration.coerceAtLeast(0L))
                                                )
                                                gestureHint = if (delta < 0) "-10s" else "+10s"
                                            }
                                        }
                                    )
                                }.pointerInput(uri, player) {
                                    detectHorizontalDragGestures(
                                        onDragStart = {
                                            seekPreviewPosition = player?.currentPosition ?: 0L
                                            seekDragOffset = 0f
                                            draggingSeek = true
                                        },
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            seekDragOffset += dragAmount
                                            val duration = (player?.duration ?: 0L).coerceAtLeast(0L)
                                            val base = player?.currentPosition ?: seekPreviewPosition
                                            val limit = duration.takeIf { it > 0L } ?: Long.MAX_VALUE
                                            seekPreviewPosition = (base + (seekDragOffset * 100f).toLong()).coerceIn(0L, limit)
                                            gestureHint = "Seek • " + mediaClock(seekPreviewPosition)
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
                                        val next = (current - (dragAmount / 45f).toInt()).coerceIn(0, max)
                                        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
                                        volume = next.toFloat() / max.coerceAtLeast(1)
                                        gestureHint = "Volume " + (volume * 100).toInt() + "%"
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
                                        if (draggingSeek) "Seek • " + mediaClock(seekPreviewPosition) else gestureHint,
                                        color = Color.White,
                                        style = MaterialTheme.typography.labelLarge,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                                    )
                                }
                            }
                            }
                            if (controlsLocked && !inPip) {
                                Surface(modifier = Modifier.align(Alignment.CenterHorizontally), color = Color.Black.copy(alpha = 0.55f), shape = MaterialTheme.shapes.extraLarge, onClick = { controlsLocked = false }) {
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Lock, null, tint = Color.White)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Controls locked • Tap to unlock", color = Color.White, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                            if (!inPip) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (isLandscape) {
                                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close player", tint = Color.White) }
                                    IconButton(onClick = { controlsLocked = !controlsLocked }) {
                                        Icon(if (controlsLocked) Icons.Default.Lock else Icons.Default.LockOpen, "Lock controls", tint = Color.White)
                                    }
                                    IconButton(onClick = { rotationDegrees = (rotationDegrees + 90) % 360 }) {
                                        Icon(Icons.Default.ScreenRotation, "Rotate video", tint = Color.White)
                                    }
                                    IconButton(onClick = {
                                        orientationLocked = !orientationLocked
                                        activity?.requestedOrientation = if (orientationLocked) ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                                    }) {
                                        Icon(Icons.Default.ScreenLockRotation, "Lock orientation", tint = Color.White)
                                    }
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                        TextButton(onClick = {
                                            runCatching {
                                                activity?.enterPictureInPictureMode(pipParams())
                                            }
                                        }) { Text("PiP", color = Color.White) }
                                    }
                                }
                                TextButton(onClick = { player?.seekToPreviousMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) { Text("Prev", color = Color.White) }
                                TextButton(onClick = { player?.seekToNextMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) { Text("Next", color = Color.White) }
                                IconButton(onClick = { player?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) } }) { Icon(Icons.Default.FastRewind, "Back 10 seconds", tint = Color.White) }
                                IconButton(onClick = { player?.let { it.seekTo((it.currentPosition + 10_000).coerceAtMost(it.duration.coerceAtLeast(0))) } }) { Icon(Icons.Default.FastForward, "Forward 10 seconds", tint = Color.White) }
                                TextButton(onClick = {
                                    // Fit <-> Zoom only. Fill would stretch and
                                    // distort the picture, so it is not offered.
                                    fitMode = if (fitMode == AspectRatioFrameLayout.RESIZE_MODE_FIT)
                                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                    else AspectRatioFrameLayout.RESIZE_MODE_FIT
                                }) { Text(if (fitMode == AspectRatioFrameLayout.RESIZE_MODE_ZOOM) "Zoom" else "Fit", color = Color.White, maxLines = 1, softWrap = false) }
                            }
                        } else {
                            Spacer(Modifier.weight(0.6f))
                            Surface(
                                modifier = Modifier.size(196.dp).align(Alignment.CenterHorizontally),
                                shape = MaterialTheme.shapes.extraLarge,
                                color = Color(0xFF17243A)
                            ) {
                                if (trackMetadata?.artwork != null && !trackMetadata!!.artwork!!.isRecycled) {
                                    Image(
                                        bitmap = trackMetadata!!.artwork!!.asImageBitmap(),
                                        contentDescription = "Album artwork",
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    val albumArtUri by produceState<android.net.Uri?>(null, currentAudioUri) {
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
                                    if (albumArtUri != null) {
                                        AsyncImage(
                                            model = albumArtUri,
                                            contentDescription = "Album artwork",
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.fillMaxSize()
                                        )
                                    } else {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Album, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(132.dp))
                                            Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(52.dp))
                                        }
                                    }
                                }
                            }
                            Spacer(Modifier.height(20.dp))
                            Text(audioTitle, color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 20.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                            Text(
                                audioArtist.ifBlank { "Unknown artist" },
                                color = Color.LightGray, modifier = Modifier.align(Alignment.CenterHorizontally), style = MaterialTheme.typography.bodySmall
                            )
                            if (audioAlbum.isNotBlank()) {
                                Text(
                                    audioAlbum,
                                    color = Color(0xFF9CA3AF),
                                    modifier = Modifier.align(Alignment.CenterHorizontally).padding(top = 3.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            Spacer(Modifier.height(18.dp))
                            Slider(
                                value = if (audioDuration > 0L) audioPosition.coerceAtMost(audioDuration).toFloat() else 0f,
                                onValueChange = {
                                    audioSeekInProgress = true
                                    audioPosition = it.toLong()
                                },
                                onValueChangeFinished = {
                                    player?.seekTo(audioPosition.coerceIn(0L, audioDuration.coerceAtLeast(0L)))
                                    audioSeekInProgress = false
                                },
                                valueRange = 0f..audioDuration.coerceAtLeast(1L).toFloat(),
                                modifier = Modifier.fillMaxWidth().padding(horizontal = 18.dp)
                            )
                            Row(Modifier.fillMaxWidth().padding(horizontal = 22.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text(mediaClock(audioPosition), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                                Text("-" + mediaClock((audioDuration - audioPosition).coerceAtLeast(0L)), color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                            }
                            Spacer(Modifier.height(8.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                                IconButton(onClick = { shuffleEnabled = !shuffleEnabled; mediaSettings.edit().putBoolean("shuffle_enabled", shuffleEnabled).apply(); player?.shuffleModeEnabled = shuffleEnabled }) {
                                    Icon(Icons.Default.Shuffle, "Toggle shuffle", tint = if (shuffleEnabled) Color(0xFF8CB8FF) else Color.LightGray)
                                }
                                IconButton(onClick = { player?.seekToPreviousMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) {
                                    Icon(Icons.Default.SkipPrevious, "Previous track", tint = Color.White, modifier = Modifier.size(34.dp))
                                }
                                IconButton(onClick = { player?.seekTo((player?.currentPosition ?: 0L).minus(10_000L).coerceAtLeast(0L)) }) {
                                    Icon(Icons.Default.Replay10, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                                FilledIconButton(onClick = {
                                    player?.let { if (it.isPlaying) it.pause() else it.play() }
                                }, modifier = Modifier.size(66.dp)) {
                                    Icon(if (audioIsPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, "Play or pause", modifier = Modifier.size(38.dp))
                                }
                                IconButton(onClick = {
                                    val duration = (player?.duration ?: 0L).coerceAtLeast(0L)
                                    player?.seekTo(((player?.currentPosition ?: 0L) + 10_000L).coerceAtMost(duration))
                                }) {
                                    Icon(Icons.Default.Forward10, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp))
                                }
                                IconButton(onClick = { player?.seekToNextMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) {
                                    Icon(Icons.Default.SkipNext, "Next track", tint = Color.White, modifier = Modifier.size(34.dp))
                                }
                                IconButton(onClick = {
                                    equalizerData = PlaybackService.snapshotEqualizer()
                                    showEqualizer = true
                                }) { Icon(Icons.Default.Equalizer, "Open equalizer", tint = Color.White) }
                                IconButton(onClick = {
                                    repeatMode = when (repeatMode) {
                                        androidx.media3.common.Player.REPEAT_MODE_OFF -> androidx.media3.common.Player.REPEAT_MODE_ALL
                                        androidx.media3.common.Player.REPEAT_MODE_ALL -> androidx.media3.common.Player.REPEAT_MODE_ONE
                                        else -> androidx.media3.common.Player.REPEAT_MODE_OFF
                                    }
                                    mediaSettings.edit().putInt("repeat_mode", repeatMode).apply()
                                    player?.repeatMode = repeatMode
                                }) {
                                    Icon(Icons.Default.Repeat, "Change repeat mode", tint = if (repeatMode == androidx.media3.common.Player.REPEAT_MODE_OFF) Color.LightGray else Color(0xFF8CB8FF))
                                }
                            }
                            Text(
                                when (repeatMode) {
                                    androidx.media3.common.Player.REPEAT_MODE_ONE -> "Repeat one"
                                    androidx.media3.common.Player.REPEAT_MODE_ALL -> "Repeat all"
                                    else -> if (shuffleEnabled) "Shuffle on" else "Playing from folder"
                                },
                                color = Color.LightGray, style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.align(Alignment.CenterHorizontally)
                            )
                            Spacer(Modifier.weight(0.6f))
                        }
                        if (kind == MediaKind.AUDIO && !inPip) Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VolumeUp, null, tint = Color.White)
                            Slider(value = volume, onValueChange = { volume = it; mediaSettings.edit().putFloat("player_volume", it).apply(); player?.volume = it }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
                            Text("${(volume * 100).toInt()}%", color = Color.White, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    MediaKind.IMAGE -> {
                        var scale by remember(uri) { mutableFloatStateOf(1f) }
                        var offsetX by remember(uri) { mutableFloatStateOf(0f) }
                        var offsetY by remember(uri) { mutableFloatStateOf(0f) }
                        Box(Modifier.fillMaxWidth().weight(1f).pointerInput(uri) {
                            detectTransformGestures { _, pan, zoomChange, _ ->
                                scale = (scale * zoomChange).coerceIn(1f, 6f); offsetX += pan.x; offsetY += pan.y
                            }
                        }, contentAlignment = Alignment.Center) {
                            AsyncImage(model = coil.request.ImageRequest.Builder(context).data(uri).crossfade(true).build(),
                                contentDescription = fileName, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale; translationX = offsetX; translationY = offsetY })
                        }
                        Row(Modifier.fillMaxWidth().padding(12.dp), horizontalArrangement = Arrangement.Center) {
                            TextButton(onClick = { scale = 1f; offsetX = 0f; offsetY = 0f }) { Text("Reset zoom", color = Color.White) }
                        }
                    }
                    MediaKind.PDF -> {
                        var pageIndex by remember(uri) { mutableIntStateOf(0) }
                        var pdfScale by remember(uri) { mutableFloatStateOf(1f) }
                        var pdfOffsetX by remember(uri) { mutableFloatStateOf(0f) }
                        var pdfOffsetY by remember(uri) { mutableFloatStateOf(0f) }
                        val pdfState by produceState<Pair<Bitmap, Int>?>(initialValue = null, uri, pageIndex) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openFileDescriptor(uri, "r")!!.use { descriptor ->
                                        PdfRenderer(descriptor).use { renderer ->
                                            if (renderer.pageCount == 0) null else {
                                                val index = pageIndex.coerceIn(0, renderer.pageCount - 1)
                                                renderer.openPage(index).use { page ->
                                                    val factor = minOf(2f, 2400f / maxOf(page.width, page.height).toFloat()).coerceAtLeast(0.5f)
                                                    val bitmap = Bitmap.createBitmap((page.width * factor).toInt().coerceAtLeast(1), (page.height * factor).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                                    bitmap to renderer.pageCount
                                                }
                                            }
                                        }
                                    }
                                }.getOrNull()
                            }
                        }
                        val rendered = pdfState
                        DisposableEffect(rendered?.first) {
                            val pageBitmap = rendered?.first
                            onDispose { pageBitmap?.takeIf { !it.isRecycled }?.recycle() }
                        }
                        if (rendered != null) {
                            Box(Modifier.fillMaxWidth().weight(1f).pointerInput(uri, pageIndex) {
                                detectTransformGestures { _, pan, zoomChange, _ ->
                                    pdfScale = (pdfScale * zoomChange).coerceIn(1f, 5f)
                                    pdfOffsetX += pan.x
                                    pdfOffsetY += pan.y
                                }
                            }, contentAlignment = Alignment.Center) {
                                Image(rendered.first.asImageBitmap(), contentDescription = "PDF page ${pageIndex + 1}",
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize().graphicsLayer {
                                        scaleX = pdfScale; scaleY = pdfScale
                                        translationX = pdfOffsetX; translationY = pdfOffsetY
                                    })
                            }
                            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0); pdfScale = 1f; pdfOffsetX = 0f; pdfOffsetY = 0f }, enabled = pageIndex > 0) { Text("Previous", color = Color.White) }
                                Text("${pageIndex + 1} / ${rendered.second}", color = Color.White)
                                TextButton(onClick = { pageIndex = (pageIndex + 1).coerceAtMost(rendered.second - 1); pdfScale = 1f; pdfOffsetX = 0f; pdfOffsetY = 0f }, enabled = pageIndex < rendered.second - 1) { Text("Next", color = Color.White) }
                                TextButton(onClick = { pdfScale = 1f; pdfOffsetX = 0f; pdfOffsetY = 0f }) { Text("Fit", color = Color.White) }
                            }
                        } else {
                            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(Icons.Default.PictureAsPdf, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(56.dp))
                                Spacer(Modifier.height(12.dp))
                                Text("PDF cannot be rendered", color = Color.White, style = MaterialTheme.typography.titleMedium)
                                Text("The file may be encrypted, damaged, or unavailable.", color = Color.LightGray)
                            }
                        }
                    }
                    MediaKind.TEXT -> {
                        val textContent by produceState(initialValue = "Loading document…", uri) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                                        val buffer = CharArray(8192)
                                        val output = StringBuilder()
                                        var count = reader.read(buffer)
                                        while (output.length < 1_000_000 && count > 0) {
                                            output.append(buffer, 0, minOf(count, 1_000_000 - output.length))
                                            if (output.length < 1_000_000) count = reader.read(buffer)
                                        }
                                        output.toString()
                                    } ?: "Cannot read this document."
                                }.getOrElse { "Cannot read document: ${it.message}" }
                            }
                        }
                        val lineCount = remember(textContent) { textContent.count { it == '\n' } + 1 }
                        Column(Modifier.fillMaxSize()) {
                            Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 14.dp, vertical = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                Text("$lineCount lines", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                                Text(if (textContent.length >= 1_000_000) "Preview limited to 1 MB" else "${textContent.length} characters", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                            }
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(textContent, color = Color(0xFFE5E7EB), fontFamily = FontFamily.Monospace,
                                    modifier = Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp))
                            }
                        }
                    }
                    MediaKind.ARCHIVE -> {
                        val entries by produceState(initialValue = "Reading archive…", uri) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openInputStream(uri)?.use { input ->
                                        ZipInputStream(input).use { zip ->
                                            buildString {
                                                var entry = zip.nextEntry; var count = 0
                                                while (entry != null && count < 5000) {
                                                    append(if (entry.isDirectory) "FOLDER " else "FILE   "); append(entry.name); append('\n')
                                                    entry = zip.nextEntry; count++
                                                }
                                            }
                                        }
                                    } ?: "Cannot open archive."
                                }.getOrElse { "Archive error: ${it.message}" }
                            }
                        }
                        Text(entries, color = Color.White, modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp))
                    }
                    MediaKind.OTHER -> {
                        Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Description, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(72.dp))
                            Spacer(Modifier.height(16.dp))
                            Text(fileName, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(mime ?: "Unknown document type", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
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
                                Text("Open with another app")
                            }
                            Text("Your original file will not be modified.", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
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
        .replace(Regex("[^A-Za-z0-9._-]+"), "_").trim('_').ifBlank { "video" }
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
            context.contentResolver.update(output, ContentValues().apply {
                put(MediaStore.Images.Media.IS_PENDING, 0)
            }, null, null)
        }
        return displayName
    } catch (failure: Throwable) {
        runCatching { context.contentResolver.delete(output, null, null) }
        throw failure
    }
}
