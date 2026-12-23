package com.yan.videoplayer

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.DateUtils
import android.text.format.Formatter
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class Video(val uri: Uri, val name: String, val duration: Long, val size: Long, val folder: String)

private val colors = darkColorScheme(
    primary = Color(0xFFFF7A1A), background = Color(0xFF0F1115),
    surface = Color(0xFF1A1D24), onBackground = Color(0xFFF2F3F5), onSurface = Color(0xFFF2F3F5)
)

class MainActivity : ComponentActivity() {
    private var resumes by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); resumes++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize(), color = colors.background) { Library(resumes) }
            }
        }
    }
}

private val permissions = when {
    Build.VERSION.SDK_INT >= 34 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
    Build.VERSION.SDK_INT >= 33 -> arrayOf(Manifest.permission.READ_MEDIA_VIDEO)
    else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
}

private fun Context.canRead() = permissions.any { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

@Composable
fun Library(resumes: Int) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(context.canRead()) }
    var videos by remember { mutableStateOf(emptyList<Video>()) }
    var query by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = context.canRead(); refresh++
    }
    LaunchedEffect(resumes, refresh) {
        granted = context.canRead()
        videos = if (granted) withContext(Dispatchers.IO) { loadVideos(context) } else emptyList()
    }
    Column(Modifier.fillMaxSize().systemBarsPadding().padding(horizontal = 16.dp)) {
        Text("Videos", style = MaterialTheme.typography.headlineMedium, modifier = Modifier.padding(vertical = 12.dp))
        if (!granted) {
            Button(onClick = { ask.launch(permissions) }) { Text("Video များကို ကြည့်ခွင့်ပြုပါ") }
            return@Column
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, placeholder = { Text("Search") })
        if (Build.VERSION.SDK_INT >= 34) TextButton(onClick = { ask.launch(permissions) }) { Text("Video ထပ်ရွေးရန်") }
        val shown = videos.filter { it.name.contains(query, true) || it.folder.contains(query, true) }
        if (shown.isEmpty()) Text("Video မတွေ့ပါ", Modifier.padding(top = 24.dp))
        LazyColumn { items(shown, key = { it.uri.toString() }) { VideoRow(it) } }
    }
}

@Composable
private fun VideoRow(video: Video) {
    val context = LocalContext.current
    val thumb by produceState<Bitmap?>(null, video.uri) {
        value = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.loadThumbnail(video.uri, Size(320, 180), null) }.getOrNull()
        }
    }
    Row(
        Modifier.fillMaxWidth().clickable {
            context.startActivity(Intent(context, PlayerActivity::class.java).setData(video.uri))
        }.padding(vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(128.dp, 72.dp).background(MaterialTheme.colorScheme.surface)) {
            thumb?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        }
        Column(Modifier.padding(start = 12.dp)) {
            Text(video.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                "${DateUtils.formatElapsedTime(video.duration / 1000)} · ${Formatter.formatShortFileSize(context, video.size)} · ${video.folder}",
                style = MaterialTheme.typography.bodySmall, maxLines = 1
            )
        }
    }
}

private fun loadVideos(context: Context): List<Video> {
    val base = MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    val columns = arrayOf(
        MediaStore.Video.Media._ID, MediaStore.Video.Media.DISPLAY_NAME, MediaStore.Video.Media.DURATION,
        MediaStore.Video.Media.SIZE, MediaStore.Video.Media.BUCKET_DISPLAY_NAME
    )
    val result = mutableListOf<Video>()
    context.contentResolver.query(base, columns, null, null, "${MediaStore.Video.Media.DATE_ADDED} DESC")?.use {
        while (it.moveToNext()) result += Video(
            ContentUris.withAppendedId(base, it.getLong(0)), it.getString(1) ?: "Video",
            it.getLong(2), it.getLong(3), it.getString(4) ?: ""
        )
    }
    return result
}
