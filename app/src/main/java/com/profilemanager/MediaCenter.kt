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
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.documentfile.provider.DocumentFile
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.MoreExecutors
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil.compose.AsyncImage
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.zip.ZipInputStream

private enum class MediaKind { VIDEO, AUDIO, IMAGE, PDF, TEXT, ARCHIVE, OTHER }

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
    val mime = remember(uri, fileName) {
        DocumentFile.fromSingleUri(context, uri)?.type
            ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(fileName.substringAfterLast('.', "").lowercase())
    }
    val kind = remember(fileName, mime) { mediaKind(fileName, mime) }
    var speed by remember(uri) { mutableFloatStateOf(1f) }
    var speedMenu by remember(uri) { mutableStateOf(false) }
    var volume by remember(uri) { mutableFloatStateOf(1f) }
    var fitMode by remember(uri) { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var rotationDegrees by remember(uri) { mutableIntStateOf(0) }
    var orientationLocked by remember(uri) { mutableStateOf(false) }
    var controlsLocked by remember(uri) { mutableStateOf(false) }
    var playlistMenu by remember(uri) { mutableStateOf(false) }
    var draggingSeek by remember(uri) { mutableStateOf(false) }
    var seekPreviewPosition by remember(uri) { mutableLongStateOf(0L) }
    var seekDragOffset by remember(uri) { mutableFloatStateOf(0f) }
    var subtitleMessage by remember(uri) { mutableStateOf("Checking subtitles…") }
    var sleepMinutes by remember(uri) { mutableIntStateOf(0) }
    var sleepRemaining by remember(uri) { mutableIntStateOf(0) }
    var sleepMenu by remember(uri) { mutableStateOf(false) }
    var gestureHint by remember(uri) { mutableStateOf("Left: brightness • Right: volume") }
    var showEqualizer by remember(uri) { mutableStateOf(false) }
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
    val startIndex = playlist.indexOf(uri).coerceAtLeast(0)

    val sessionToken = remember(context) {
        SessionToken(context, ComponentName(context, PlaybackService::class.java))
    }
    var player by remember { mutableStateOf<MediaController?>(null) }
    DisposableEffect(sessionToken) {
        val future = MediaController.Builder(context, sessionToken).buildAsync()
        future.addListener({ player = runCatching { future.get() }.getOrNull() }, MoreExecutors.directExecutor())
        onDispose {
            MediaController.releaseFuture(future)
            player = null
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
            val resumeIndex = savedUri?.let { saved -> playlist.indexOf(saved) }
                ?.takeIf { it >= 0 } ?: startIndex
            val resumeUri = playlist.getOrNull(resumeIndex) ?: uri
            val resumePosition = prefs.getLong("position:" + resumeUri.toString(), 0L)
            val items = playlist.map { itemUri ->
                MediaItem.Builder().setUri(itemUri)
                    .setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(if (itemUri == uri) fileName else itemUri.lastPathSegment ?: "Media")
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
    LaunchedEffect(player, uri) {
        val controller = player ?: return@LaunchedEffect
        if (kind == MediaKind.VIDEO) {
            val stem = fileName.substringBeforeLast('.', fileName)
            val sub = DocumentFile.fromSingleUri(context, uri)?.parentFile?.listFiles()?.firstOrNull {
                val n = it.name ?: ""
                n.substringBeforeLast('.', n).equals(stem, true) && n.substringAfterLast('.', "").lowercase() in setOf("srt", "vtt")
            }
            if (sub != null) runCatching {
                val ext = sub.name?.substringAfterLast('.', "")?.lowercase()
                val cfg = MediaItem.SubtitleConfiguration.Builder(sub.uri)
                    .setMimeType(if (ext == "vtt") MimeTypes.TEXT_VTT else MimeTypes.APPLICATION_SUBRIP)
                    .setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
                val activeUri = controller.currentMediaItem?.localConfiguration?.uri ?: uri
                val activeIndex = playlist.indexOf(activeUri).takeIf { it >= 0 } ?: startIndex
                val activePosition = controller.currentPosition
                val items = playlist.map { itemUri ->
                    val builder = MediaItem.Builder().setUri(itemUri)
                    if (itemUri == activeUri) builder.setSubtitleConfigurations(listOf(cfg))
                    builder.setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                        .setTitle(if (itemUri == uri) fileName else itemUri.lastPathSegment ?: "Media")
                        .build()).build()
                }
                controller.setMediaItems(items, activeIndex, activePosition)
                controller.prepare()
                controller.playWhenReady = true
                subtitleMessage = "Auto subtitle: " + (sub.name ?: "loaded")
            }.onFailure { subtitleMessage = "Subtitle auto-load failed" }
            else subtitleMessage = "No matching SRT/VTT subtitle found"
        }
    }
    LaunchedEffect(sleepMinutes) {
        if (sleepMinutes > 0) {
            sleepRemaining = sleepMinutes
            while (sleepRemaining > 0) { kotlinx.coroutines.delay(60_000); sleepRemaining-- }
            player?.pause()
            sleepMinutes = 0
        }
    }

    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { subtitleUri ->
        val controller = player
        if (subtitleUri != null && controller != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(subtitleUri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val subMime = when (subtitleUri.lastPathSegment?.substringAfterLast('.', "")?.lowercase()) {
                "vtt" -> MimeTypes.TEXT_VTT
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val subtitle = MediaItem.SubtitleConfiguration.Builder(subtitleUri)
                .setMimeType(subMime).setLanguage("und").setSelectionFlags(C.SELECTION_FLAG_DEFAULT).build()
            val activeUri = controller.currentMediaItem?.localConfiguration?.uri ?: uri
            val activeIndex = playlist.indexOf(activeUri).takeIf { it >= 0 } ?: startIndex
            val activePosition = controller.currentPosition
            val items = playlist.map { itemUri ->
                val builder = MediaItem.Builder().setUri(itemUri)
                if (itemUri == activeUri) builder.setSubtitleConfigurations(listOf(subtitle))
                builder.setMediaMetadata(androidx.media3.common.MediaMetadata.Builder()
                    .setTitle(if (itemUri == uri) fileName else itemUri.lastPathSegment ?: "Media")
                    .build()).build()
            }
            controller.setMediaItems(items, activeIndex, activePosition)
            controller.prepare()
            controller.playWhenReady = kind == MediaKind.VIDEO
            subtitleMessage = "External subtitle loaded"
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = Color(0xFF080B12)) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(Color(0xFF111827)).padding(horizontal = 8.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Close", tint = Color.White) }
                    Column(Modifier.weight(1f)) {
                        Text(fileName, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${kind.name} • ${mediaFormatBytes(fileSize)}", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                    }
                    if (kind == MediaKind.VIDEO) {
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
                            TextButton(onClick = { playlistMenu = true }) { Text("List " + playlist.size, color = Color.White) }
                            DropdownMenu(expanded = playlistMenu, onDismissRequest = { playlistMenu = false }) {
                                playlist.forEachIndexed { index, itemUri ->
                                    DropdownMenuItem(
                                        text = { Text(itemUri.lastPathSegment?.substringAfterLast('/') ?: "Track " + (index + 1), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                        onClick = { player?.seekTo(index, 0L); player?.play(); playlistMenu = false }
                                    )
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { sleepMenu = true }) { Text(if (sleepRemaining > 0) "Sleep " + sleepRemaining + "m" else "Timer", color = Color.White) }
                            DropdownMenu(expanded = sleepMenu, onDismissRequest = { sleepMenu = false }) {
                                listOf(0, 15, 30, 45, 60, 90).forEach { minutes ->
                                    DropdownMenuItem(text = { Text(if (minutes == 0) "Cancel timer" else minutes.toString() + " minutes") }, onClick = { sleepMinutes = minutes; sleepMenu = false })
                                }
                            }
                        }
                        Box {
                            TextButton(onClick = { speedMenu = true }) { Text("${speed}×", color = Color.White) }
                            DropdownMenu(expanded = speedMenu, onDismissRequest = { speedMenu = false }) {
                                listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { value ->
                                    DropdownMenuItem(text = { Text("${value}×") }, onClick = {
                                        speed = value; player?.setPlaybackSpeed(value); speedMenu = false
                                    })
                                }
                            }
                        }
                    }
                }
                when (kind) {
                    MediaKind.VIDEO, MediaKind.AUDIO -> {
                        if (kind == MediaKind.VIDEO) {
                            Box(Modifier.fillMaxWidth().weight(1f)) {
                            AndroidView(factory = { viewContext ->
                                PlayerView(viewContext).apply {
                                    this.player = player
                                    useController = !controlsLocked
                                    controllerShowTimeoutMs = 4000
                                    setShowSubtitleButton(true)
                                    setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                                    resizeMode = fitMode
                                    keepScreenOn = true
                                }
                            }, update = { it.player = player; it.resizeMode = fitMode; it.useController = !controlsLocked }, modifier = Modifier.fillMaxSize().graphicsLayer { rotationZ = rotationDegrees.toFloat() })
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
                            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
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
                                Spacer(Modifier.weight(1f))
                                TextButton(onClick = { subtitlePicker.launch(arrayOf("application/x-subrip", "text/vtt", "text/plain", "*/*")) }) {
                                    Icon(Icons.Default.Subtitles, null, tint = Color.White); Text("Subtitle", color = Color.White)
                                }
                            }
                            Text(subtitleMessage, color = Color.LightGray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 16.dp))
                            Text(if (draggingSeek) "Seeking • " + (seekPreviewPosition / 1000L) + "s" else gestureHint, color = Color.LightGray, style = MaterialTheme.typography.labelSmall, modifier = Modifier.padding(horizontal = 16.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { showEqualizer = !showEqualizer }) { Text("Equalizer", color = Color.White) }
                            }
                            if (showEqualizer) {
                                Text("Equalizer controls are temporarily unavailable with background playback.", color = Color.LightGray, modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        } else {
                            Spacer(Modifier.weight(1f))
                            Icon(Icons.Default.MusicNote, null, tint = Color.White, modifier = Modifier.size(76.dp).align(Alignment.CenterHorizontally))
                            Text(fileName, color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally), maxLines = 1)
                            AndroidView(factory = { viewContext -> PlayerView(viewContext).apply { this.player = player; useController = true; controllerShowTimeoutMs = 5000 } },
                                update = { it.player = player }, modifier = Modifier.fillMaxWidth().height(150.dp))
                            Spacer(Modifier.weight(1f))
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VolumeUp, null, tint = Color.White)
                            Slider(value = volume, onValueChange = { volume = it; player?.volume = it }, valueRange = 0f..1f, modifier = Modifier.weight(1f))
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
                        val pdfState by produceState<Pair<Bitmap, Int>?>(initialValue = null, uri, pageIndex) {
                            value = withContext(Dispatchers.IO) {
                                runCatching {
                                    context.contentResolver.openFileDescriptor(uri, "r")!!.use { descriptor ->
                                        PdfRenderer(descriptor).use { renderer ->
                                            if (renderer.pageCount == 0) null else {
                                                val index = pageIndex.coerceIn(0, renderer.pageCount - 1)
                                                renderer.openPage(index).use { page ->
                                                    val bitmap = Bitmap.createBitmap((page.width * 2).coerceAtLeast(1), (page.height * 2).coerceAtLeast(1), Bitmap.Config.ARGB_8888)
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
                        if (rendered != null) {
                            Image(rendered.first.asImageBitmap(), contentDescription = "PDF page", contentScale = ContentScale.Fit, modifier = Modifier.fillMaxWidth().weight(1f))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { pageIndex = (pageIndex - 1).coerceAtLeast(0) }, enabled = pageIndex > 0) { Text("Previous", color = Color.White) }
                                Text("${pageIndex + 1} / ${rendered.second}", color = Color.White)
                                TextButton(onClick = { pageIndex = (pageIndex + 1).coerceAtMost(rendered.second - 1) }, enabled = pageIndex < rendered.second - 1) { Text("Next", color = Color.White) }
                            }
                        } else Text("PDF cannot be rendered. It may be encrypted or damaged.", color = Color.White, modifier = Modifier.padding(24.dp))
                    }
                    MediaKind.TEXT -> {
                        val textContent by produceState(initialValue = "Loading text…", uri) {
                            value = withContext(Dispatchers.IO) {
                                runCatching { context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText().take(1_000_000) } ?: "Cannot read this document." }
                                    .getOrElse { "Cannot read document: ${it.message}" }
                            }
                        }
                        Text(textContent, color = Color(0xFFE5E7EB), fontFamily = FontFamily.Monospace,
                            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp))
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
                            Text("This file type does not have an in-app renderer yet.", color = Color.White)
                            Text(mime ?: "Unknown MIME type", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                            Text("The original file is unchanged.", color = Color.LightGray, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }
        }
    }
}

private fun mediaFormatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024.0 && index < units.lastIndex)
    return java.text.DecimalFormat("#,##0.##").format(value) + " " + units[index]
}
