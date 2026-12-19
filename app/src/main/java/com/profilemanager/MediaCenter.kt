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

@androidx.media3.common.util.UnstableApi
@SuppressLint("ProduceStateDoesNotAssignValue")
@Composable
internal fun MediaCenter(uri: android.net.Uri, fileName: String, fileSize: Long, onClose: () -> Unit) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val frameCaptureScope = rememberCoroutineScope()
    var frameCaptureBusy by remember(uri) { mutableStateOf(false) }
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
    var gestureHint by remember(uri) { mutableStateOf("Left: brightness • Right: volume") }
    var showEqualizer by remember(uri) { mutableStateOf(false) }
    var equalizerData by remember(uri) { mutableStateOf<EqualizerSnapshot?>(null) }
    var equalizerPresetMenu by remember(uri) { mutableStateOf(false) }
    var externalSubtitleName by remember(uri) { mutableStateOf<String?>(null) }
    var playbackError by remember(uri) { mutableStateOf<String?>(null) }
    var shuffleEnabled by remember(uri) { mutableStateOf(mediaSettings.getBoolean("shuffle_enabled", false)) }
    var repeatMode by remember(uri) { mutableIntStateOf(mediaSettings.getInt("repeat_mode", androidx.media3.common.Player.REPEAT_MODE_OFF).coerceIn(androidx.media3.common.Player.REPEAT_MODE_OFF, androidx.media3.common.Player.REPEAT_MODE_ONE)) }
    var audioIsPlaying by remember(uri) { mutableStateOf(false) }
    var audioTitle by remember(uri) { mutableStateOf(fileName.substringBeforeLast(".")) }
    var audioArtist by remember(uri) { mutableStateOf("Local audio") }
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
    val playlist = remember(uri, kind) {
        runCatching { DocumentFile.fromSingleUri(context, uri)?.parentFile?.listFiles()
            ?.filter { it.isFile && mediaKind(it.name ?: "", it.type) == kind && (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) }
            ?.sortedBy { it.name?.lowercase() ?: "" }?.map { it.uri }.orEmpty()
        }.getOrDefault(emptyList()).let { if (uri in it) it else listOf(uri) }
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
                playbackError = "${error.errorCodeName}: ${error.message ?: "Playback failed"}"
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
    }

    LaunchedEffect(player, uri, kind) {
        val controller = player ?: return@LaunchedEffect
        if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
            val savedUri = prefs.getString(currentItemKey, null)?.let { android.net.Uri.parse(it) }
            val resumeIndex = savedUri?.let { saved -> queueUris.indexOf(saved) }
                ?.takeIf { it >= 0 } ?: startIndex
            val resumeUri = queueUris.getOrNull(resumeIndex) ?: uri
            val resumePosition = prefs.getLong("position:" + resumeUri.toString(), 0L)
            val items = queueUris.map { itemUri ->
                val itemName = if (itemUri == uri) fileName else itemUri.lastPathSegment ?: "Media"
                val itemMime = runCatching {
                    context.contentResolver.getType(itemUri)
                        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(
                            itemName.substringAfterLast('.', "").lowercase()
                        )
                }.getOrNull()
                MediaItem.Builder().setUri(itemUri)
                    .apply { itemMime?.let { setMimeType(it) } }
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(itemName)
                        .build())
                    .build()
            }
            controller.setMediaItems(items, resumeIndex, resumePosition)
            controller.prepare()
            controller.playWhenReady = true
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
                audioTitle = player?.currentMediaItem?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() } ?: fileName.substringBeforeLast(".")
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
        audioArtist = metadata?.artist?.takeIf { it.isNotBlank() } ?: "Local audio"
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
                        ?: itemUri?.lastPathSegment?.substringAfterLast('/')?.substringBeforeLast('.')
                            ?.takeIf { it.isNotBlank() }
                        ?: "Unknown track"
                )
                .setArtist(metadata?.artist?.takeIf { it.isNotBlank() } ?: "Local audio")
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
                        Box {
                            OutlinedButton(onClick = { equalizerPresetMenu = true }, enabled = info.presets.isNotEmpty()) { Text("Presets") }
                            DropdownMenu(expanded = equalizerPresetMenu, onDismissRequest = { equalizerPresetMenu = false }) {
                                info.presets.forEachIndexed { index, preset ->
                                    DropdownMenuItem(text = { Text(preset) }, onClick = {
                                        PlaybackService.useEqualizerPreset(index)
                                        equalizerData = PlaybackService.snapshotEqualizer()
                                        equalizerPresetMenu = false
                                    })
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

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(), color = Color(0xFF080B12)) {
            Column(Modifier.fillMaxSize()) {
                if (!isLandscape || kind != MediaKind.VIDEO) {
                Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(fileName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${kind.name} • ${mediaFormatBytes(fileSize)}", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                    if (kind == MediaKind.VIDEO) {
                        IconButton(onClick = {
                            if (!frameCaptureBusy) {
                                val capturePositionMs = player?.currentPosition ?: 0L
                                frameCaptureBusy = true
                                frameCaptureScope.launch {
                                    val result = withContext(Dispatchers.IO) {
                                        runCatching {
                                            val retriever = MediaMetadataRetriever()
                                            try {
                                                retriever.setDataSource(context, uri)
                                                val frame = retriever.getFrameAtTime(capturePositionMs * 1_000L, MediaMetadataRetriever.OPTION_CLOSEST)
                                                    ?: error("This frame could not be captured.")
                                                val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss_SSS", java.util.Locale.US).format(java.util.Date())
                                                val values = ContentValues().apply {
                                                    put(MediaStore.Images.Media.DISPLAY_NAME, "ProFrame_$stamp.jpg")
                                                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Pro File Manager")
                                                        put(MediaStore.Images.Media.IS_PENDING, 1)
                                                    }
                                                }
                                                val output = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                                                    ?: error("Could not create photo in Gallery.")
                                                try {
                                                    context.contentResolver.openOutputStream(output)?.use { stream ->
                                                        check(frame.compress(Bitmap.CompressFormat.JPEG, 96, stream)) { "Could not save captured frame." }
                                                    } ?: error("Could not open photo output.")
                                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                                                        context.contentResolver.update(output, ContentValues().apply {
                                                            put(MediaStore.Images.Media.IS_PENDING, 0)
                                                        }, null, null)
                                                    }
                                                    output
                                                } catch (failure: Throwable) {
                                                    context.contentResolver.delete(output, null, null)
                                                    throw failure
                                                } finally {
                                                    frame.recycle()
                                                }
                                            } finally {
                                                retriever.release()
                                            }
                                        }
                                    }
                                    frameCaptureBusy = false
                                    result.onSuccess {
                                        android.widget.Toast.makeText(context, "Frame saved to Gallery • Pictures/Pro File Manager", android.widget.Toast.LENGTH_LONG).show()
                                    }.onFailure {
                                        android.widget.Toast.makeText(context, it.message ?: "Could not capture frame.", android.widget.Toast.LENGTH_LONG).show()
                                    }
                                }
                            }
                        }, enabled = !frameCaptureBusy) {
                            if (frameCaptureBusy) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
                            else Icon(Icons.Default.PhotoCamera, "Capture video frame", tint = Color.White)
                        }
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
                                activity?.enterPictureInPictureMode(
                                    PictureInPictureParams.Builder()
                                        .setAspectRatio(Rational(16, 9))
                                        .build()
                                )
                            }
                        }) { Text("PiP", color = Color.White) }
                    }
                    if (kind == MediaKind.VIDEO || kind == MediaKind.AUDIO) {
                        Box {
                            TextButton(onClick = { playlistMenu = true }) { Text("Queue " + queueUris.size, color = Color.White) }
                            DropdownMenu(expanded = playlistMenu, onDismissRequest = { playlistMenu = false }) {
                                queueUris.forEachIndexed { index, itemUri ->
                                    DropdownMenuItem(
                                        text = { Text(itemUri.lastPathSegment?.substringAfterLast('/') ?: "Track " + (index + 1), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        onClick = { player?.seekTo(index, 0L); player?.play(); playlistMenu = false },
                                        trailingIcon = {
                                            Row {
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
                                                    enabled = queueUris.size > 1 && index != (player?.currentMediaItemIndex ?: -1),
                                                    onClick = {
                                                        player?.removeMediaItem(index)
                                                        queueUris.removeAt(index)
                                                    }
                                                ) { Icon(Icons.Default.Close, "Remove from queue") }
                                            }
                                        }
                                    )
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { sleepMenu = true }) { Text(if (sleepRemaining > 0) "Sleep " + sleepRemaining + "m" else "Timer", color = Color.White) }
                            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                                listOf(0, 15, 30, 45, 60, 90).forEach { minutes ->
                                    DropdownMenuItem(text = { Text(if (minutes == 0) "Cancel timer" else minutes.toString() + " minutes") }, onClick = { sleepMinutes = minutes; if (minutes == 0) sleepRemaining = 0; sleepMenu = false })
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { speedMenu = true }) { Text("${speed}×", color = Color.White) }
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
                            Box(if (isLandscape) Modifier.fillMaxWidth().weight(1f) else Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
                            AndroidView(factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    this.player = player
                                    useController = !controlsLocked
                                    controllerShowTimeoutMs = 5000
                                    controllerHideOnTouch = true
                                    setShowSubtitleButton(true)
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_ALWAYS)
                                    setKeepContentOnPlayerReset(true)
                                    resizeMode = fitMode
                                    keepScreenOn = true
                                }
                            }, update = { it.player = player; it.resizeMode = fitMode; it.useController = !controlsLocked; it.setShowSubtitleButton(true) }, modifier = (if (isLandscape) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)).graphicsLayer { rotationZ = rotationDegrees.toFloat() })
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
                            if (!controlsLocked) {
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
                                            gestureHint = "Seek preview • " + (seekPreviewPosition / 1000L) + "s"
                                        },
                                        onDragEnd = {
                                            player?.seekTo(seekPreviewPosition)
                                            draggingSeek = false
                                            gestureHint = "Seeked to " + (seekPreviewPosition / 1000L) + "s"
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
                            }
                            if (controlsLocked) {
                                Surface(modifier = Modifier.align(Alignment.CenterHorizontally), color = Color.Black.copy(alpha = 0.55f), shape = MaterialTheme.shapes.extraLarge, onClick = { controlsLocked = false }) {
                                    Row(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Lock, null, tint = Color.White)
                                        Spacer(Modifier.width(8.dp))
                                        Text("Controls locked • Tap to unlock", color = Color.White, style = MaterialTheme.typography.labelLarge)
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                                                activity?.enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
                                            }
                                        }) { Text("PiP", color = Color.White) }
                                    }
                                }
                                TextButton(onClick = { player?.seekToPreviousMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) { Text("Prev", color = Color.White) }
                                TextButton(onClick = { player?.seekToNextMediaItem() }, enabled = (player?.mediaItemCount ?: 0) > 1) { Text("Next", color = Color.White) }
                                IconButton(onClick = { player?.let { it.seekTo((it.currentPosition - 10_000).coerceAtLeast(0)) } }) { Icon(Icons.Default.FastRewind, "Back 10 seconds", tint = Color.White) }
                                IconButton(onClick = { player?.let { it.seekTo((it.currentPosition + 10_000).coerceAtMost(it.duration.coerceAtLeast(0))) } }) { Icon(Icons.Default.FastForward, "Forward 10 seconds", tint = Color.White) }
                                TextButton(onClick = {
                                    fitMode = when (fitMode) {
                                        AspectRatioFrameLayout.RESIZE_MODE_FIT -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                        AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_FILL
                                        else -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                                    }
                                }) { Text(when (fitMode) { AspectRatioFrameLayout.RESIZE_MODE_ZOOM -> "Zoom"; AspectRatioFrameLayout.RESIZE_MODE_FILL -> "Fill"; else -> "Fit" }, color = Color.White) }
                            }
                            Text(
                                if (draggingSeek) "Seeking • " + (seekPreviewPosition / 1000L) + "s"
                                else externalSubtitleName?.let { "Subtitle: " + it } ?: gestureHint,
                                color = Color.LightGray,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 16.dp),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (!isLandscape) {
                                Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text(fileName, color = Color.White, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text("LOCAL VIDEO  •  " + mediaFormatBytes(fileSize), color = Color(0xFF9CA3AF), style = MaterialTheme.typography.labelMedium)
                                    Text("Up Next", color = Color.White, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    queueUris.forEachIndexed { index, queuedUri ->
                                        if (index != (player?.currentMediaItemIndex ?: -1)) {
                                            TextButton(onClick = { player?.seekTo(index, 0L); player?.play() }) { Text(queuedUri.lastPathSegment?.substringAfterLast("/") ?: "Queued video", maxLines = 1, overflow = TextOverflow.Ellipsis) }
                                        }
                                    }
                                }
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
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.Default.Album, null, tint = Color(0xFF8CB8FF), modifier = Modifier.size(132.dp))
                                        Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(52.dp))
                                    }
                                }
                            }
                            Spacer(Modifier.height(20.dp))
                            Text(audioTitle, color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally).padding(horizontal = 20.dp), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleLarge)
                            Text(
                                audioArtist,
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
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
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
