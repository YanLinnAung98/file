package com.profilemanager

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ExportException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream


@Composable
private fun SelectedConverterFile(name: String, subtitle: String, onRemove: () -> Unit) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyMedium, maxLines = 2)
                Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            IconButton(onClick = onRemove) { Icon(Icons.Default.Close, contentDescription = "Remove selected file") }
        }
    }
}

@Composable
private fun FormatTile(
    format: String,
    description: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Card(
        modifier.clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceVariant
        ),
        border = if (selected) androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null
    ) {
        Column(
            Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(format, style = MaterialTheme.typography.titleLarge,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(description, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

private fun converterDisplayName(context: Context, uri: Uri): String =
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(cursor.getColumnIndexOrThrow(OpenableColumns.DISPLAY_NAME)) else null
        }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Selected file"

private fun converterFileSize(context: Context, uri: Uri): String {
    val bytes = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)
    if (bytes < 0L) return "size unknown"
    val units = arrayOf("B", "KB", "MB", "GB")
    var value = bytes.toDouble()
    var unit = 0
    while (value >= 1024 && unit < units.lastIndex) { value /= 1024; unit++ }
    return String.format(java.util.Locale.US, "%.1f %s", value, units[unit])
}

private suspend fun mergePdfDocuments(context: Context, sources: List<Uri>): String = withContext(Dispatchers.IO) {
    if (sources.size < 2) throw IOException("Select at least two PDF files.")
    val document = PdfDocument()
    try {
        var pageNumber = 0
        sources.forEach { uri ->
            withOpenPdf(context, uri) { renderer ->
                if (pageNumber + renderer.pageCount > 200) throw IOException("Merged PDF exceeds the 200-page safety limit.")
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        val scale = minOf(1.5f, 1800f / page.width.coerceAtLeast(1), 1800f / page.height.coerceAtLeast(1))
                        val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            pageNumber++
                            val outPage = document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, pageNumber).create())
                            outPage.canvas.drawBitmap(bitmap, 0f, 0f, null)
                            document.finishPage(outPage)
                        } finally { bitmap.recycle() }
                    }
                }
            }
        }
        val name = "merged_${System.currentTimeMillis()}.pdf"
        saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
        "Merged ${sources.size} PDFs (${pageNumber} pages) into ${name}."
    } finally { document.close() }
}

private data class ConverterExport(val name: String, val uri: String)

@OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)
@Composable
internal fun ConverterCenter(modifier: Modifier = Modifier, initialCategory: String = "All") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val converterSettings = remember(context) { context.getSharedPreferences("converter_settings", Context.MODE_PRIVATE) }
    var imageUri by remember { mutableStateOf<Uri?>(null) }
    var batchImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var pdfUri by remember { mutableStateOf<Uri?>(null) }
    var imageFormat by remember { mutableStateOf(converterSettings.getString("image_format", "JPEG") ?: "JPEG") }
    var jpegQuality by remember { mutableFloatStateOf(converterSettings.getFloat("jpeg_quality", 92f).coerceIn(40f, 100f)) }
    var status by remember { mutableStateOf("Choose a conversion task to get started.") }
    var working by remember { mutableStateOf(false) }
    var exports by remember { mutableStateOf(loadConverterExports(context)) }
    var selectedCategory by remember { mutableStateOf(if (initialCategory in setOf("Video", "Audio", "Image", "PDF")) initialCategory else "Video") }
    var imageName by remember { mutableStateOf<String?>(null) }
    var pdfName by remember { mutableStateOf<String?>(null) }
    var batchImageNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchPdfUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchPdfNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var maxImageDimension by remember { mutableIntStateOf(converterSettings.getInt("max_image_dimension", 3000).let { if (it in setOf(1200, 1600, 2048, 3000)) it else 3000 }) }
    var rotationDegrees by remember { mutableIntStateOf(0) }
    var flipHorizontal by remember { mutableStateOf(false) }
    var pdfPageRange by remember { mutableStateOf("1-3") }
    var audioUri by remember { mutableStateOf<Uri?>(null) }
    var audioName by remember { mutableStateOf<String?>(null) }
    var videoUri by remember { mutableStateOf<Uri?>(null) }
    var videoName by remember { mutableStateOf<String?>(null) }
    var videoResolution by remember { mutableIntStateOf(converterSettings.getInt("video_resolution", 1080).let { if (it in setOf(480, 720, 1080)) it else 1080 }) }
    var batchAudio by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchVideo by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var videoTarget by remember { mutableStateOf("MP4") }
    var audioFormat by remember { mutableStateOf("M4A") }
    var convertJobs by remember { mutableStateOf<List<ConvertJob>>(emptyList()) }
    var nextJobId by remember { mutableIntStateOf(1) }
    var activeTransformer by remember { mutableStateOf<Transformer?>(null) }
    var activeMediaCancel by remember { mutableStateOf<(() -> Unit)?>(null) }
    var mediaProgress by remember { mutableFloatStateOf(0f) }

    fun runConversion(label: String, block: suspend () -> String) {
        if (working) return
        scope.launch {
            working = true
            status = "$label in progress…"
            val result = runCatching { withContext(Dispatchers.IO) { block() } }
            status = result.fold(
                onSuccess = { "✓ $it" },
                onFailure = { error ->
                    val rootCause = generateSequence(error) { it.cause }.last()
                    "Conversion failed: ${rootCause.message ?: error.message ?: rootCause.javaClass.simpleName}"
                }
            )
            exports = loadConverterExports(context)
            working = false
        }
    }

    fun updateJob(id: Int, transform: (ConvertJob) -> ConvertJob) {
        convertJobs = convertJobs.map { if (it.id == id) transform(it) else it }
    }

    /** Run batch jobs one by one; one bad file never stops the queue. */
    fun runConvertQueue(items: List<Pair<Uri, String>>, targetLabel: String, convert: suspend (Uri, (Float) -> Unit) -> String) {
        if (working || items.isEmpty()) return
        val jobs = items.map { (uri, name) ->
            ConvertJob(nextJobId++, name, targetLabel, "Waiting", 0f, "")
        }
        convertJobs = jobs
        scope.launch {
            working = true
            var done = 0
            var failed = 0
            items.forEachIndexed { index, (uri, _) ->
                val job = jobs[index]
                updateJob(job.id) { it.copy(state = "Converting", progress = 0f) }
                mediaProgress = 0f
                val result = runCatching {
                    convert(uri) { progress ->
                        mediaProgress = progress
                        updateJob(job.id) { it.copy(progress = progress) }
                    }
                }
                result.fold(
                    onSuccess = { output ->
                        done++
                        updateJob(job.id) { it.copy(state = "Done", progress = 1f, message = output) }
                    },
                    onFailure = { error ->
                        failed++
                        val rootCause = generateSequence(error) { it.cause }.last()
                        updateJob(job.id) {
                            it.copy(state = "Failed", progress = 0f,
                                message = rootCause.message ?: "Conversion failed")
                        }
                    }
                )
            }
            status = "Queue finished: $done converted" +
                (if (failed > 0) ", $failed failed (see queue below)" else "") +
                ". Outputs are in the Exports hub."
            exports = loadConverterExports(context)
            mediaProgress = 0f
            working = false
        }
    }

    fun exportImageInternally(format: String) {
        val source = imageUri ?: return
        val ext = format.lowercase()
        val mime = when (format) { "JPEG" -> "image/jpeg"; "PNG" -> "image/png"; else -> "image/webp" }
        runConversion("Image to $format") {
            val original = decodeScaledBitmap(context, source, maxImageDimension)
            val bitmap = transformConverterImage(original, rotationDegrees, flipHorizontal)
            try {
                val name = "converted_" + System.currentTimeMillis() + "." + ext
                saveToConverterFolder(context, name, mime) { output ->
                    val compression = when (format) { "JPEG" -> Bitmap.CompressFormat.JPEG; "PNG" -> Bitmap.CompressFormat.PNG; else -> Bitmap.CompressFormat.WEBP }
                    @Suppress("DEPRECATION")
                    if (!bitmap.compress(compression, if (format == "JPEG" || format == "WEBP") jpegQuality.toInt() else 100, output)) throw IOException("$format encoder failed")
                }
                "Exported $name to Exports folder."
            } finally {
                if (bitmap !== original) bitmap.recycle()
                original.recycle()
            }
        }
    }

    fun exportBatchImagesInternally(format: String) {
        if (batchImages.isEmpty()) return
        val ext = format.lowercase()
        val mime = when (format) { "JPEG" -> "image/jpeg"; "PNG" -> "image/png"; else -> "image/webp" }
        runConversion("Batch image conversion") {
            if (batchImages.size > 100) throw IOException("For reliability, convert no more than 100 images per batch.")
            var completed = 0
            batchImages.forEachIndexed { index, source ->
                val original = decodeScaledBitmap(context, source, maxImageDimension)
                val bitmap = transformConverterImage(original, rotationDegrees, flipHorizontal)
                try {
                    val name = "batch_${System.currentTimeMillis()}_${index + 1}.$ext"
                    saveToConverterFolder(context, name, mime) { output ->
                        val compression = when (format) { "JPEG" -> Bitmap.CompressFormat.JPEG; "PNG" -> Bitmap.CompressFormat.PNG; else -> Bitmap.CompressFormat.WEBP }
                        @Suppress("DEPRECATION")
                        if (!bitmap.compress(compression, if (format == "JPEG" || format == "WEBP") jpegQuality.toInt() else 100, output)) {
                            throw IOException("$format encoder failed for image ${index + 1}")
                        }
                    }
                    completed++
                } finally {
                    if (bitmap !== original) bitmap.recycle()
                    original.recycle()
                }
            }
            "Converted $completed images to $format. Files saved in Exports folder."
        }
    }

    fun exportImagePdfInternally() {
        val source = imageUri ?: return
        runConversion("Image to PDF") {
            val bitmap = decodeScaledBitmap(context, source, maxImageDimension)
            val document = PdfDocument()
            try {
                document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create()).also { page ->
                    page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                    document.finishPage(page)
                }
                val name = "image_${System.currentTimeMillis()}.pdf"
                saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
                "Exported $name to Exports folder."
            } finally { document.close(); bitmap.recycle() }
        }
    }

    fun exportBatchPdfInternally() {
        val sources = batchImages
        if (sources.isEmpty()) return
        runConversion("Batch images to PDF") {
            val document = PdfDocument()
            try {
                sources.forEachIndexed { index, uri ->
                    val bitmap = decodeScaledBitmap(context, uri, maxImageDimension)
                    try {
                        val page = document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, index + 1).create())
                        page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                        document.finishPage(page)
                    } finally { bitmap.recycle() }
                }
                val name = "images_${System.currentTimeMillis()}.pdf"
                saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
                "Combined ${sources.size} images into $name."
            } finally { document.close() }
        }
    }

    fun exportPdfPagesZip() {
        val source = pdfUri ?: return
        runConversion("Export all PDF pages") {
            val name = "pdf_pages_${System.currentTimeMillis()}.zip"
            saveToConverterFolder(context, name, "application/zip") { raw ->
                ZipOutputStream(raw).use { zip ->
                    withOpenPdf(context, source) { renderer ->
                        if (renderer.pageCount > 300) throw IOException("PDF exceeds the 300-page safety limit.")
                        for (index in 0 until renderer.pageCount) {
                            renderer.openPage(index).use { page ->
                                val scale = minOf(2f, 2400f / page.width.coerceAtLeast(1), 2400f / page.height.coerceAtLeast(1))
                                val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                                try {
                                    Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                    zip.putNextEntry(ZipEntry("page_${(index + 1).toString().padStart(3, '0')}.png"))
                                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, zip)) throw IOException("PNG encoder failed on page ${index + 1}")
                                    zip.closeEntry()
                                } finally { bitmap.recycle() }
                            }
                        }
                    }
                }
            }
            "Exported all PDF pages as PNG files in $name."
        }
    }

    var converterPickerOpen by remember { mutableStateOf(false) }
    var converterPickerCategory by remember { mutableStateOf("image") }
    var converterPickerMultiple by remember { mutableStateOf(false) }
    var converterPickerFolder by remember { mutableStateOf<DocumentFile?>(null) }
    var converterPickerRoot by remember { mutableStateOf<DocumentFile?>(null) }
    var converterPickerItems by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var converterPickerSelected by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var converterPickerLoading by remember { mutableStateOf(false) }

    fun openConverterPicker(category: String, multiple: Boolean = false) {
        converterPickerCategory = category
        converterPickerMultiple = multiple
        converterPickerSelected = emptyMap()
        val savedTree = context.getSharedPreferences("file_manager_settings", Context.MODE_PRIVATE)
            .getString("phone_tree_uri", null)
        val root = runCatching {
            if (!savedTree.isNullOrBlank()) DocumentFile.fromTreeUri(context, Uri.parse(savedTree))
            else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager())
                DocumentFile.fromFile(Environment.getExternalStorageDirectory())
            else DocumentFile.fromFile(context.getExternalFilesDir(null) ?: context.filesDir)
        }.getOrNull()
        if (root == null || !root.exists() || !root.isDirectory) {
            status = "Storage folder ကို မဖွင့်နိုင်ပါ။ File Manager ထဲတွင် Storage access ကို ခွင့်ပြုပြီး ပြန်ကြိုးစားပါ။"
            return
        }
        converterPickerRoot = root
        converterPickerFolder = root
        converterPickerOpen = true
    }

    fun applyConverterPickerSelection(uris: List<Uri>) {
        when (converterPickerCategory) {
            "image" -> {
                imageUri = uris.firstOrNull()
                imageName = imageUri?.let { converterDisplayName(context, it) }
                if (imageUri != null) status = "Image ready: ${imageName ?: "Selected image"}. Choose an output format."
            }
            "images" -> {
                batchImages = uris
                batchImageNames = uris.map { converterDisplayName(context, it) }
                if (uris.isNotEmpty()) status = "${uris.size} images selected and ready for a multi-page PDF."
            }
            "pdf" -> {
                pdfUri = uris.firstOrNull()
                pdfName = pdfUri?.let { converterDisplayName(context, it) }
                if (pdfUri != null) status = "PDF ready: ${pdfName ?: "Selected PDF"}. Choose an export task."
            }
            "pdfs" -> {
                batchPdfUris = uris
                batchPdfNames = uris.map { converterDisplayName(context, it) }
                if (uris.isNotEmpty()) status = "${uris.size} PDF files selected for merging."
            }
            "audio" -> {
                audioUri = uris.firstOrNull()
                audioName = audioUri?.let { converterDisplayName(context, it) }
                if (audioUri != null) status = "Audio ready: " + (audioName ?: "Selected audio")
            }
            "audios" -> {
                batchAudio = uris
                if (uris.isNotEmpty()) status = "${uris.size} audio files ready in the queue."
            }
            "videos" -> {
                batchVideo = uris
                if (uris.isNotEmpty()) status = "${uris.size} video files ready in the queue."
            }
            "video" -> {
                videoUri = uris.firstOrNull()
                videoName = videoUri?.let { converterDisplayName(context, it) }
                if (videoUri != null) status = "Video ready: " + (videoName ?: "Selected video")
            }
        }
        converterPickerOpen = false
    }

    LaunchedEffect(converterPickerOpen, converterPickerFolder?.uri) {
        if (converterPickerOpen) {
            val folder = converterPickerFolder ?: return@LaunchedEffect
            converterPickerLoading = true
            converterPickerItems = withContext(Dispatchers.IO) {
                runCatching { folder.listFiles().filter { doc ->
                    doc.isDirectory || run {
                        val name = doc.name.orEmpty().lowercase()
                        val mime = doc.type.orEmpty().lowercase()
                        when (converterPickerCategory) {
                            "image", "images" -> mime.startsWith("image/") || name.substringAfterLast('.', "") in setOf("jpg","jpeg","png","gif","webp","bmp","heic")
                            "pdf", "pdfs" -> mime == "application/pdf" || name.endsWith(".pdf")
                            "audio", "audios" -> mime.startsWith("audio/") || name.substringAfterLast('.', "") in setOf("mp3","wav","aac","m4a","flac","ogg","opus")
                            "video", "videos" -> mime.startsWith("video/") || name.substringAfterLast('.', "") in setOf("mp4","mkv","mov","avi","webm","3gp")
                            else -> true
                        }
                    }
                }.sortedWith(compareBy<DocumentFile> { !it.isDirectory }.thenBy { it.name?.lowercase().orEmpty() }) }.getOrDefault(emptyList())
            }
            converterPickerLoading = false
        }
    }

    if (converterPickerOpen) {
        AlertDialog(
            onDismissRequest = { converterPickerOpen = false },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Choose inside Pro File Manager")
                    Text(converterPickerFolder?.name ?: "Phone Storage", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                }
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = converterPickerFolder?.uri != converterPickerRoot?.uri,
                            onClick = { converterPickerFolder = converterPickerFolder?.parentFile }) {
                            Text("↑ Up")
                        }
                        Spacer(Modifier.weight(1f))
                        Text("${converterPickerSelected.size} selected", style = MaterialTheme.typography.labelSmall)
                    }
                    HorizontalDivider()
                    if (converterPickerLoading) {
                        Box(Modifier.fillMaxWidth().height(180.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else if (converterPickerItems.isEmpty()) {
                        Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) { Text("No matching files or folders here.") }
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 330.dp)) {
                            items(converterPickerItems, key = { it.uri.toString() }) { doc ->
                                val uri = doc.uri.toString()
                                val selected = uri in converterPickerSelected
                                Row(
                                    Modifier.fillMaxWidth().clickable {
                                        if (doc.isDirectory) converterPickerFolder = doc
                                        else if (converterPickerMultiple) converterPickerSelected =
                                            if (selected) converterPickerSelected - uri else converterPickerSelected + (uri to doc.uri)
                                        else applyConverterPickerSelection(listOf(doc.uri))
                                    }.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(if (doc.isDirectory) Icons.Default.Folder else when (converterPickerCategory) {
                                        "image", "images" -> Icons.Default.Image
                                        "pdf", "pdfs" -> Icons.Default.PictureAsPdf
                                        "audio", "audios" -> Icons.Default.AudioFile
                                        else -> Icons.Default.Movie
                                    }, null, tint = MaterialTheme.colorScheme.primary)
                                    Spacer(Modifier.width(10.dp))
                                    Text(doc.name ?: "Unnamed", modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    if (doc.isDirectory) Icon(Icons.Default.ChevronRight, null)
                                    else if (converterPickerMultiple) Checkbox(checked = selected, onCheckedChange = {
                                        converterPickerSelected = if (it) converterPickerSelected + (uri to doc.uri) else converterPickerSelected - uri
                                    })
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (converterPickerMultiple) TextButton(onClick = {
                    val selectedUris = converterPickerSelected.values.toList()
                    applyConverterPickerSelection(selectedUris)
                }) { Text("Use selected") }
            },
            dismissButton = { TextButton(onClick = { converterPickerOpen = false }) { Text("Cancel") } }
        )
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Converter Center header (one theme with the rest of the app).
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)) {
                Icon(Icons.Default.Transform, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.padding(12.dp).size(30.dp))
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text("Converter Center", style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                Text("Pick a category, pick a format, add files — outputs go to the Exports hub.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Category tabs, Format Factory style.
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                Triple("Video", Icons.Default.VideoLibrary, Color(0xFF8E63CE)),
                Triple("Audio", Icons.Default.LibraryMusic, Color(0xFFE39A32)),
                Triple("Image", Icons.Default.PhotoLibrary, Color(0xFF16A085)),
                Triple("PDF", Icons.Default.PictureAsPdf, Color(0xFFE15B64))
            ).forEach { (category, icon, accent) ->
                val label = if (category == "Image") "Picture" else category
                val selected = selectedCategory == category
                Card(
                    Modifier.weight(1f).clickable(enabled = !working) { selectedCategory = category },
                    colors = CardDefaults.cardColors(
                        containerColor = if (selected) accent.copy(alpha = 0.18f) else MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(
                        Modifier.fillMaxWidth().padding(vertical = 12.dp, horizontal = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(icon, null, tint = accent, modifier = Modifier.size(26.dp))
                        Text(label, style = MaterialTheme.typography.labelLarge,
                            fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else androidx.compose.ui.text.font.FontWeight.Normal)
                    }
                }
            }
        }
        // Target format tiles for the chosen category.
        Text("Convert to", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        when (selectedCategory) {
            "Video" -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FormatTile("MP4", "1080p • Best quality", videoTarget == "MP4" && videoResolution == 1080, Modifier.weight(1f)) {
                        videoTarget = "MP4"; videoResolution = 1080
                        converterSettings.edit().putInt("video_resolution", 1080).apply()
                    }
                    FormatTile("MP4", "720p • Balanced", videoTarget == "MP4" && videoResolution == 720, Modifier.weight(1f)) {
                        videoTarget = "MP4"; videoResolution = 720
                        converterSettings.edit().putInt("video_resolution", 720).apply()
                    }
                    FormatTile("MP4", "480p • Small file", videoTarget == "MP4" && videoResolution == 480, Modifier.weight(1f)) {
                        videoTarget = "MP4"; videoResolution = 480
                        converterSettings.edit().putInt("video_resolution", 480).apply()
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FormatTile("M4A", "Extract audio from video", videoTarget == "EXTRACT", Modifier.weight(1f)) { videoTarget = "EXTRACT" }
                    Spacer(Modifier.weight(2f))
                }
            }
            "Audio" -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FormatTile("M4A", "AAC • Small, high quality", audioFormat == "M4A", Modifier.weight(1f)) { audioFormat = "M4A" }
                    FormatTile("WAV", "Lossless • Large file", audioFormat == "WAV", Modifier.weight(1f)) { audioFormat = "WAV" }
                    Spacer(Modifier.weight(1f))
                }
                Text("MP3/OGG/FLAC encoding is not built into Android, so those targets are not offered — M4A plays everywhere MP3 does.",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            "Image" -> {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("JPEG" to "Photo • Small", "PNG" to "Lossless", "WEBP" to "Web • Smallest").forEach { (format, desc) ->
                        FormatTile(if (format == "JPEG") "JPG" else format, desc, imageFormat == format, Modifier.weight(1f)) {
                            imageFormat = format
                            converterSettings.edit().putString("image_format", format).apply()
                        }
                    }
                }
            }
            else -> {
                Text("Merge PDFs, export pages as images, or extract a page range — tools below.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // Conversion queue (batch jobs with per-file state).
        if (convertJobs.isNotEmpty()) {
            ElevatedCard(Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Conversion queue", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            "${convertJobs.count { it.state == "Done" }}/${convertJobs.size} done",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (!working) {
                            TextButton(onClick = { convertJobs = emptyList() }) { Text("Clear") }
                        }
                    }
                    convertJobs.forEach { job ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                when (job.state) {
                                    "Done" -> Icons.Default.CheckCircle
                                    "Failed" -> Icons.Default.ErrorOutline
                                    "Converting" -> Icons.Default.Sync
                                    else -> Icons.Default.HourglassEmpty
                                },
                                null,
                                tint = when (job.state) {
                                    "Done" -> Color(0xFF2E9E5B)
                                    "Failed" -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.primary
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(Modifier.width(9.dp))
                            Column(Modifier.weight(1f)) {
                                Text(job.name, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    when (job.state) {
                                        "Done" -> "Done → ${job.message}"
                                        "Failed" -> "Failed: ${job.message}"
                                        "Converting" -> "Converting to ${job.target}… ${(job.progress * 100).toInt()}%"
                                        else -> "Waiting • to ${job.target}"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = if (job.state == "Failed") MaterialTheme.colorScheme.error
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis
                                )
                                if (job.state == "Converting") {
                                    LinearProgressIndicator(
                                        progress = { job.progress.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().padding(top = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                    if (working && activeTransformer != null) {
                        TextButton(onClick = { activeMediaCancel?.invoke() }) { Text("Cancel current conversion") }
                    }
                }
            }
        }
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (working) Icons.Default.Transform else Icons.Default.CheckCircle, null,
                        tint = if (status.startsWith("Conversion failed") || status.startsWith("Media conversion failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(if (working) "Processing" else "Conversion status", style = MaterialTheme.typography.titleSmall)
                }
                Text(status, style = MaterialTheme.typography.bodySmall,
                    color = if (status.startsWith("Conversion failed") || status.startsWith("Media conversion failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                if (working) {
                    LinearProgressIndicator(progress = { mediaProgress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text("${(mediaProgress * 100).toInt()}%", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (activeTransformer != null) {
                        TextButton(onClick = { activeMediaCancel?.invoke() ?: activeTransformer?.cancel() }) {
                            Text("Cancel conversion")
                        }
                    }
                }
            }
        }
        if (selectedCategory == "Image") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Image Converter", style = MaterialTheme.typography.titleMedium)
                }
                if (imageUri == null) Text("Choose an image to convert between JPEG, PNG and WEBP, resize it, or create a PDF.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(imageName ?: "Selected image", "IMAGE • ${converterFileSize(context, imageUri!!)}", onRemove = { imageUri = null; imageName = null })
                OutlinedButton(onClick = { openConverterPicker("image") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (imageUri == null) "＋ Add Image" else "Replace Image") }
                Text("Maximum output dimension", style = MaterialTheme.typography.labelMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(3000 to "Original", 2048 to "2K", 1600 to "1600", 1200 to "1200").forEachIndexed { index, option ->
                        SegmentedButton(selected = maxImageDimension == option.first, onClick = { maxImageDimension = option.first; converterSettings.edit().putInt("max_image_dimension", option.first).apply() }, shape = SegmentedButtonDefaults.itemShape(index, 4), enabled = !working) { Text(option.second) }
                    }
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("JPEG", "PNG", "WEBP").forEachIndexed { index, format ->
                        SegmentedButton(selected = imageFormat == format, onClick = { imageFormat = format; converterSettings.edit().putString("image_format", format).apply() }, shape = SegmentedButtonDefaults.itemShape(index, 3), enabled = !working) { Text(format) }
                    }
                }
                if (imageFormat == "JPEG" || imageFormat == "WEBP") {
                    Text("Output quality: " + jpegQuality.toInt() + "%", style = MaterialTheme.typography.labelMedium)
                    Slider(value = jpegQuality, onValueChange = { jpegQuality = it; converterSettings.edit().putFloat("jpeg_quality", it).apply() }, valueRange = 40f..100f, enabled = !working)
                }
                Text("Rotate image", style = MaterialTheme.typography.labelMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(0, 90, 180, 270).forEachIndexed { index, angle ->
                        SegmentedButton(selected = rotationDegrees == angle, onClick = { rotationDegrees = angle }, shape = SegmentedButtonDefaults.itemShape(index, 4), enabled = !working) { Text(angle.toString() + "°") }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = flipHorizontal, onCheckedChange = { flipHorizontal = it }, enabled = !working)
                    Text("Flip horizontally")
                }
                Button(onClick = { exportImageInternally(imageFormat) }, enabled = imageUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert & Export to App Folder") }
                OutlinedButton(onClick = { exportImagePdfInternally() }, enabled = imageUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert Image to PDF • Export") }
                HorizontalDivider()
                Text("Batch conversion", style = MaterialTheme.typography.titleSmall)
                Text(if (batchImages.isEmpty()) "Select multiple images and combine them into one PDF." else "${batchImages.size} images ready: ${batchImageNames.take(3).joinToString(", ")}${if (batchImages.size > 3) " +${batchImages.size - 3} more" else ""}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openConverterPicker("images", multiple = true) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("＋ Add Multiple Images") }
                Button(onClick = {
                    val format = imageFormat
                    val quality = jpegQuality
                    val maxDim = maxImageDimension
                    val rotation = rotationDegrees
                    val flip = flipHorizontal
                    runConvertQueue(batchImages.map { it to converterDisplayName(context, it) }, format) { uri, _ ->
                        withContext(Dispatchers.IO) {
                            val ext = format.lowercase()
                            val mime = when (format) { "JPEG" -> "image/jpeg"; "PNG" -> "image/png"; else -> "image/webp" }
                            val original = decodeScaledBitmap(context, uri, maxDim)
                            val bitmap = transformConverterImage(original, rotation, flip)
                            try {
                                val name = converterDisplayName(context, uri).substringBeforeLast('.') +
                                    "_converted_" + System.currentTimeMillis() + "." + ext
                                saveToConverterFolder(context, name, mime) { output ->
                                    val compression = when (format) {
                                        "JPEG" -> Bitmap.CompressFormat.JPEG
                                        "PNG" -> Bitmap.CompressFormat.PNG
                                        else -> Bitmap.CompressFormat.WEBP
                                    }
                                    @Suppress("DEPRECATION")
                                    if (!bitmap.compress(compression, if (format == "PNG") 100 else quality.toInt(), output))
                                        throw IOException("$format encoder failed")
                                }
                                name
                            } finally {
                                if (bitmap !== original) bitmap.recycle()
                                original.recycle()
                            }
                        }
                    }
                }, enabled = batchImages.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert All to $imageFormat") }
                OutlinedButton(onClick = { exportBatchPdfInternally() }, enabled = batchImages.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text("Combine Images into PDF") }
            }
        }
        if (selectedCategory == "PDF") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("PDF Converter", style = MaterialTheme.typography.titleMedium)
                }
                if (pdfUri == null) Text("Extract PDF pages as images, or merge several PDF documents.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(pdfName ?: "Selected PDF", "PDF • ${converterFileSize(context, pdfUri!!)}", onRemove = { pdfUri = null; pdfName = null })
                OutlinedButton(onClick = { openConverterPicker("pdf") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (pdfUri == null) "＋ Add PDF" else "Replace PDF") }
                Button(onClick = {
                    val source = pdfUri ?: return@Button
                    runConversion("PDF page export") {
                        val bitmap = renderPdfPage(context, source, 0)
                        try {
                            val name = "pdf_page_1_${System.currentTimeMillis()}.png"
                            saveToConverterFolder(context, name, "image/png") { if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoder failed") }
                            "Exported first page as $name."
                        } finally { bitmap.recycle() }
                    }
                }, enabled = pdfUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Export First Page as PNG") }
                OutlinedButton(onClick = { exportPdfPagesZip() }, enabled = pdfUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Export All Pages as PNG • ZIP") }
                HorizontalDivider()
                Text("Export selected page range as PDF", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = pdfPageRange, onValueChange = { pdfPageRange = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !working,
                    label = { Text("Page range") }, supportingText = { Text("Example: 1-3, 5, 8-10") }
                )
                Button(onClick = {
                    val source = pdfUri ?: return@Button
                    runConversion("PDF page range export") { exportPdfPageRange(context, source, pdfPageRange) }
                }, enabled = pdfUri != null && pdfPageRange.isNotBlank() && !working, modifier = Modifier.fillMaxWidth()) { Text("Export Selected Pages as PDF") }
                HorizontalDivider()
                Text("Merge PDF documents", style = MaterialTheme.typography.titleSmall)
                Text(if (batchPdfUris.isEmpty()) "Select 2 or more PDF files to combine them in order." else "${batchPdfUris.size} PDFs ready: ${batchPdfNames.take(2).joinToString(", ")}${if (batchPdfUris.size > 2) " +${batchPdfUris.size - 2} more" else ""}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openConverterPicker("pdfs", multiple = true) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("＋ Select PDFs to Merge") }
                Button(onClick = { runConversion("Merge PDFs") { mergePdfDocuments(context, batchPdfUris) } }, enabled = batchPdfUris.size >= 2 && !working, modifier = Modifier.fillMaxWidth()) { Text("Merge & Export PDFs") }
            }
        }
        if (selectedCategory == "Audio") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AudioFile, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Audio Converter", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    AssistChip(onClick = {}, enabled = false, label = { Text(audioFormat) })
                }
                Text("Convert supported audio files to M4A (AAC) or WAV. Input support depends on Android's installed media decoders.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (audioUri == null) Text("No audio file selected.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(audioName ?: "Selected audio", "AUDIO • " + converterFileSize(context, audioUri!!), onRemove = { audioUri = null; audioName = null })
                OutlinedButton(onClick = { openConverterPicker("audio") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (audioUri == null) "＋ Add Audio File" else "Replace Audio File") }
                Button(onClick = {
                    val source = audioUri ?: return@Button
                    val name = audioName ?: converterDisplayName(context, source)
                    runConvertQueue(listOf(source to name), audioFormat) { uri, onProgress ->
                        if (audioFormat == "WAV") withContext(Dispatchers.IO) { convertAudioToWav(context, uri) }
                        else convertMediaSuspend(context, uri, "audio", 1080, onProgress,
                            { activeMediaCancel = it }, { activeTransformer = it })
                    }
                }, enabled = audioUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert to $audioFormat") }
                HorizontalDivider()
                Text("Batch conversion", style = MaterialTheme.typography.titleSmall)
                Text(if (batchAudio.isEmpty()) "Add several audio files and convert them all to $audioFormat."
                    else "${batchAudio.size} audio files in queue.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openConverterPicker("audios", multiple = true) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("＋ Add Multiple Audio Files") }
                Button(onClick = {
                    runConvertQueue(batchAudio.map { it to converterDisplayName(context, it) }, audioFormat) { uri, onProgress ->
                        if (audioFormat == "WAV") withContext(Dispatchers.IO) { convertAudioToWav(context, uri) }
                        else convertMediaSuspend(context, uri, "audio", 1080, onProgress,
                            { activeMediaCancel = it }, { activeTransformer = it })
                    }
                }, enabled = batchAudio.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert All to $audioFormat") }
            }
        }
        if (selectedCategory == "Video") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Movie, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Video Converter", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    AssistChip(onClick = {}, enabled = false, label = { Text(if (videoTarget == "EXTRACT") "M4A" else "MP4 ${videoResolution}p") })
                }
                Text("Transcode supported video files to H.264 MP4 with AAC audio where available. Hardware codec availability and source compatibility vary by device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (videoUri == null) Text("No video file selected.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(videoName ?: "Selected video", "VIDEO • " + converterFileSize(context, videoUri!!), onRemove = { videoUri = null; videoName = null })
                OutlinedButton(onClick = { openConverterPicker("video") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (videoUri == null) "＋ Add Video File" else "Replace Video File") }
                HorizontalDivider()
                Text("Batch conversion", style = MaterialTheme.typography.titleSmall)
                Text(if (batchVideo.isEmpty()) "Add several videos and convert them all with the settings above."
                    else "${batchVideo.size} video files in queue.", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { openConverterPicker("videos", multiple = true) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("＋ Add Multiple Video Files") }
                Button(onClick = {
                    val mode = if (videoTarget == "EXTRACT") "audio" else "video"
                    val label = if (videoTarget == "EXTRACT") "M4A" else "MP4 ${videoResolution}p"
                    runConvertQueue(batchVideo.map { it to converterDisplayName(context, it) }, label) { uri, onProgress ->
                        convertMediaSuspend(context, uri, mode, videoResolution, onProgress,
                            { activeMediaCancel = it }, { activeTransformer = it })
                    }
                }, enabled = batchVideo.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) {
                    Text(if (videoTarget == "EXTRACT") "Extract Audio from All" else "Convert All to MP4 ${videoResolution}p")
                }
                Text("Maximum output resolution", style = MaterialTheme.typography.labelMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(1080, 720, 480).forEachIndexed { index, size ->
                        SegmentedButton(selected = videoResolution == size, onClick = { videoResolution = size; converterSettings.edit().putInt("video_resolution", size).apply() }, shape = SegmentedButtonDefaults.itemShape(index, 3), enabled = !working) { Text(size.toString() + "p") }
                    }
                }
                Button(onClick = {
                    val source = videoUri ?: return@Button
                    val name = videoName ?: converterDisplayName(context, source)
                    val mode = if (videoTarget == "EXTRACT") "audio" else "video"
                    val label = if (videoTarget == "EXTRACT") "M4A" else "MP4 ${videoResolution}p"
                    runConvertQueue(listOf(source to name), label) { uri, onProgress ->
                        convertMediaSuspend(context, uri, mode, videoResolution, onProgress,
                            { activeMediaCancel = it }, { activeTransformer = it })
                    }
                }, enabled = videoUri != null && !working, modifier = Modifier.fillMaxWidth()) {
                    Text(if (videoTarget == "EXTRACT") "Extract Audio (M4A)" else "Convert to MP4 ${videoResolution}p")
                }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("In-App Exports", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text("${exports.size} files", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Download / Pro File Manager — organized by type in the Exports hub", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (exports.isEmpty()) Text("No converted files yet.", style = MaterialTheme.typography.bodySmall)
                exports.take(20).forEach { item ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(item.name, Modifier.weight(1f), maxLines = 1, style = MaterialTheme.typography.bodySmall)
                        IconButton(onClick = { openExport(context, item) }) { Icon(Icons.Default.Transform, "Open export") }
                        IconButton(onClick = { shareExport(context, item) }) { Icon(Icons.Default.Share, "Share export") }
                        IconButton(onClick = {
                            val deleted = deleteConverterExport(context, item)
                            exports = loadConverterExports(context)
                            status = if (deleted) "Deleted ${item.name}." else "Could not delete ${item.name}; check file permissions."
                        }) { Icon(Icons.Default.DeleteOutline, "Delete converted file", tint = MaterialTheme.colorScheme.error) }
                    }
                }
                if (exports.isNotEmpty()) {
                    TextButton(onClick = { clearConverterExports(context); exports = emptyList() }, modifier = Modifier.align(Alignment.End)) {
                        Icon(Icons.Default.DeleteOutline, null); Text("Clear history")
                    }
                }
            }
        }
        Text("Original files are never overwritten. Converted files are saved in the Exports hub, organized by type.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun saveToConverterFolder(context: Context, name: String, mime: String, writer: (java.io.OutputStream) -> Unit): Uri {
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, ExportFolders.relativePath(ExportFolders.categoryForMime(mime)))
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: throw IOException("Cannot create export")
        try {
            context.contentResolver.openOutputStream(uri)?.use(writer) ?: throw IOException("Cannot open export output")
            val published = context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            if (published <= 0) throw IOException("Cannot publish converted file")
            rememberConverterExport(context, name, uri.toString())
            return uri
        } catch (error: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw error
        }
    }
    val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), ExportFolders.categoryForMime(mime))
    if (!folder.exists() && !folder.mkdirs()) throw IOException("Cannot create app export folder")
    val file = File(folder, name)
    FileOutputStream(file).use(writer)
    val uri = Uri.fromFile(file)
    rememberConverterExport(context, name, uri.toString())
    return uri
}

private fun rememberConverterExport(context: Context, name: String, uri: String) {
    val prefs = context.getSharedPreferences("converter_exports", Context.MODE_PRIVATE)
    val old = prefs.getString("items", null).orEmpty().split("\n").filter { it.isNotBlank() }
    val next = (listOf("$name|$uri") + old.filterNot { it.substringAfter("|") == uri }).take(50)
    prefs.edit().putString("items", next.joinToString("\n")).apply()
}

private fun loadConverterExports(context: Context): List<ConverterExport> =
    context.getSharedPreferences("converter_exports", Context.MODE_PRIVATE)
        .getString("items", null).orEmpty().split("\n").filter { it.contains("|") }
        .mapNotNull { line -> val name = line.substringBefore("|"); val uri = line.substringAfter("|"); if (name.isBlank() || uri.isBlank()) null else ConverterExport(name, uri) }

private fun clearConverterExports(context: Context) {
    context.getSharedPreferences("converter_exports", Context.MODE_PRIVATE).edit().remove("items").apply()
}

private fun deleteConverterExport(context: Context, item: ConverterExport): Boolean {
    val uri = Uri.parse(item.uri)
    val deleted = runCatching {
        when (uri.scheme) {
            "content" -> context.contentResolver.delete(uri, null, null) > 0
            "file" -> File(uri.path ?: return false).delete()
            else -> false
        }
    }.getOrDefault(false)
    if (deleted) {
        val prefs = context.getSharedPreferences("converter_exports", Context.MODE_PRIVATE)
        val remaining = loadConverterExports(context).filterNot { it.uri == item.uri }
        prefs.edit().putString("items", remaining.joinToString("\n") { "${it.name}|${it.uri}" }).apply()
    }
    return deleted
}

private fun converterExportContentUri(context: Context, item: ConverterExport): Uri {
    val storedUri = Uri.parse(item.uri)
    if (storedUri.scheme != "file") return storedUri
    val file = File(storedUri.path ?: throw IOException("Converted file path is missing"))
    if (!file.isFile || !file.exists()) throw IOException("Converted file no longer exists")
    return FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
}

private fun converterExportMime(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "pdf" -> "application/pdf"
    "zip" -> "application/zip"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "m4a" -> "audio/mp4"
    "mp4" -> "video/mp4"
    else -> "image/png"
}

private fun openExport(context: Context, item: ConverterExport) {
    runCatching {
        val uri = converterExportContentUri(context, item)
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, converterExportMime(item.name))
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(intent)
    }.onFailure { error ->
        android.widget.Toast.makeText(context, "Cannot open export: ${error.message ?: "No compatible app"}", android.widget.Toast.LENGTH_LONG).show()
    }
}

private fun shareExport(context: Context, item: ConverterExport) {
    runCatching {
        val uri = converterExportContentUri(context, item)
        val intent = Intent(Intent.ACTION_SEND).setType(converterExportMime(item.name))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Share converted file").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { error ->
        android.widget.Toast.makeText(context, "Cannot share export: ${error.message ?: "Unable to share"}", android.widget.Toast.LENGTH_LONG).show()
    }
}


@OptIn(UnstableApi::class)
private fun startMediaConversion(
    context: Context,
    scope: CoroutineScope,
    source: Uri,
    mode: String,
    resolutionCap: Int,
    setWorking: (Boolean) -> Unit,
    setStatus: (String) -> Unit,
    refreshExports: () -> Unit,
    setTransformer: (Transformer?) -> Unit,
    setProgress: (Float) -> Unit,
    setCancel: ((() -> Unit)?) -> Unit
) {
    val audioOnly = mode == "audio"
    val extension = if (audioOnly) "m4a" else "mp4"
    val mime = if (audioOnly) "audio/mp4" else "video/mp4"
    val temp = File(context.cacheDir, "media_convert_" + System.currentTimeMillis() + "." + extension)
    val conversionFinished = java.util.concurrent.atomic.AtomicBoolean(false)
    val conversionCancelled = java.util.concurrent.atomic.AtomicBoolean(false)
    try {
        val mediaItem = MediaItem.fromUri(source)
        val editedBuilder = EditedMediaItem.Builder(mediaItem)
        if (audioOnly) {
            editedBuilder.setRemoveVideo(true)
        } else {
            val retriever = MediaMetadataRetriever()
            var scale = 1f
            try {
                retriever.setDataSource(context, source)
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val largest = maxOf(width, height)
                if (largest > 0 && largest > resolutionCap) scale = resolutionCap.toFloat() / largest.toFloat()
            } finally { retriever.release() }
            if (scale < 1f) {
                val effect = ScaleAndRotateTransformation.Builder().setScale(scale, scale).build()
                editedBuilder.setEffects(Effects(emptyList(), listOf(effect)))
            }
        }
        val listener = object : Transformer.Listener {
            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                conversionFinished.set(true)
                setCancel(null)
                setTransformer(null)
                if (conversionCancelled.get()) {
                    temp.delete()
                    setProgress(0f)
                    setStatus("Conversion cancelled. Temporary output discarded.")
                    setWorking(false)
                    setTransformer(null)
                    setCancel(null)
                    return
                }
                scope.launch {
                    val saveResult = runCatching {
                        withContext(Dispatchers.IO) {
                            val sourceName = converterDisplayName(context, source)
                            val outputName = sourceName.substringBeforeLast('.', sourceName) + "_converted_" + System.currentTimeMillis() + "." + extension
                            saveToConverterFolder(context, outputName, mime) { output -> temp.inputStream().use { it.copyTo(output) } }
                            outputName
                        }
                    }
                    saveResult.fold(
                        onSuccess = { setStatus("✓ Exported " + it + " to Exports folder.") },
                        onFailure = { setStatus("Conversion completed but export failed: " + (it.message ?: "Unable to save output")) }
                    )
                    temp.delete()
                    setProgress(1f)
                    refreshExports()
                    setWorking(false)
                    setTransformer(null)
                    setCancel(null)
                }
            }

            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                conversionFinished.set(true)
                temp.delete()
                setProgress(0f)
                setStatus(if (conversionCancelled.get()) "Conversion cancelled. Temporary output discarded." else "Media conversion failed: " + (exportException.message ?: "Unsupported or damaged media"))
                setWorking(false)
                setTransformer(null)
                setCancel(null)
            }
        }
        val builder = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(listener)
        if (!audioOnly) builder.setVideoMimeType(MimeTypes.VIDEO_H264)
        val transformer = builder.build()
        setTransformer(transformer)
        setCancel {
            if (conversionCancelled.compareAndSet(false, true)) {
                conversionFinished.set(true)
                runCatching { transformer.cancel() }
                temp.delete()
                setProgress(0f)
                setStatus("Conversion cancelled. Temporary output discarded.")
                setWorking(false)
                setTransformer(null)
                setCancel(null)
            }
        }
        setProgress(0f)
        setWorking(true)
        setStatus(if (audioOnly) "Converting audio to AAC / M4A…" else "Transcoding video to H.264 MP4…")
        transformer.start(editedBuilder.build(), temp.absolutePath)
        scope.launch {
            val progressHolder = androidx.media3.transformer.ProgressHolder()
            while (!conversionFinished.get()) {
                kotlinx.coroutines.delay(400)
                if (runCatching { transformer.getProgress(progressHolder) }.getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    setProgress(progressHolder.progress.coerceIn(0, 100) / 100f)
                }
            }
        }
    } catch (error: Throwable) {
        conversionFinished.set(true)
        temp.delete()
        setTransformer(null)
        setCancel(null)
        setProgress(0f)
        setWorking(false)
        setStatus("Cannot start media conversion: " + (error.message ?: error.javaClass.simpleName))
    }
}

private fun transformConverterImage(source: Bitmap, rotationDegrees: Int, flipHorizontal: Boolean): Bitmap {
    if (rotationDegrees == 0 && !flipHorizontal) return source
    val matrix = Matrix().apply {
        if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
        if (flipHorizontal) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

private fun exportPdfPageRange(context: Context, source: Uri, range: String): String {
    val document = PdfDocument()
    return try {
        var exported = 0
        withOpenPdf(context, source) { renderer ->
            val pages = parsePdfPageRange(range, renderer.pageCount)
            pages.forEach { pageNumber ->
                renderer.openPage(pageNumber - 1).use { page ->
                    val scale = minOf(2f, 2400f / page.width.coerceAtLeast(1), 2400f / page.height.coerceAtLeast(1))
                    val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val outputPage = document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, exported + 1).create())
                        outputPage.canvas.drawBitmap(bitmap, 0f, 0f, null)
                        document.finishPage(outputPage)
                        exported++
                    } finally { bitmap.recycle() }
                }
            }
        }
        val name = "pdf_pages_" + System.currentTimeMillis() + ".pdf"
        saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
        "Exported $exported selected pages to $name."
    } finally { document.close() }
}

private fun decodeScaledBitmap(context: Context, uri: Uri, maxDimension: Int = 3000): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: throw IOException("Cannot open image")
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid image")
    var sample = 1
    while (bounds.outWidth / sample > maxDimension || bounds.outHeight / sample > maxDimension) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Unsupported image format")
}

private fun withOpenPdf(context: Context, uri: Uri, block: (PdfRenderer) -> Unit) {
    val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open PDF")
    descriptor.use { pfd -> PdfRenderer(pfd).use(block) }
}

private fun renderPdfPage(context: Context, uri: Uri, index: Int): Bitmap {
    var result: Bitmap? = null
    withOpenPdf(context, uri) { renderer ->
        if (index !in 0 until renderer.pageCount) throw IOException("PDF page does not exist")
        renderer.openPage(index).use { page ->
            val scale = minOf(2f, 3000f / page.width.coerceAtLeast(1), 3000f / page.height.coerceAtLeast(1))
            result = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888).also { bitmap ->
                Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            }
        }
    }
    return result ?: throw IOException("Cannot render PDF page")
}

private data class ConvertJob(
    val id: Int,
    val name: String,
    val target: String,
    val state: String,
    val progress: Float,
    val message: String
)

/**
 * Convert one audio/video file with Media3 Transformer and suspend until it
 * finishes. mode "audio" = AAC/M4A (also used to extract audio from video),
 * mode "video" = H.264 MP4 capped at resolutionCap. Output goes to the
 * Exports hub subfolder for its type. Throws with a friendly message.
 */
@OptIn(UnstableApi::class)
private suspend fun convertMediaSuspend(
    context: Context,
    source: Uri,
    mode: String,
    resolutionCap: Int,
    onProgress: (Float) -> Unit,
    registerCancel: ((() -> Unit)?) -> Unit,
    registerTransformer: (Transformer?) -> Unit
): String {
    val audioOnly = mode == "audio"
    val extension = if (audioOnly) "m4a" else "mp4"
    val mime = if (audioOnly) "audio/mp4" else "video/mp4"
    val temp = File(context.cacheDir, "media_convert_" + System.currentTimeMillis() + "." + extension)
    try {
        val editedBuilder = EditedMediaItem.Builder(MediaItem.fromUri(source))
        if (audioOnly) {
            editedBuilder.setRemoveVideo(true)
        } else {
            val retriever = MediaMetadataRetriever()
            var scale = 1f
            try {
                retriever.setDataSource(context, source)
                val width = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val height = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val largest = maxOf(width, height)
                if (largest > 0 && largest > resolutionCap) scale = resolutionCap.toFloat() / largest.toFloat()
            } finally { retriever.release() }
            if (scale < 1f) {
                val effect = ScaleAndRotateTransformation.Builder().setScale(scale, scale).build()
                editedBuilder.setEffects(Effects(emptyList(), listOf(effect)))
            }
        }
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        suspendCancellableCoroutine<Unit> { continuation ->
            val listener = object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.set(true)
                    registerCancel(null); registerTransformer(null)
                    if (continuation.isActive) {
                        if (cancelled.get()) continuation.resumeWith(Result.failure(IOException("Conversion cancelled.")))
                        else continuation.resume(Unit)
                    }
                }
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished.set(true)
                    registerCancel(null); registerTransformer(null)
                    if (continuation.isActive) {
                        continuation.resumeWith(Result.failure(
                            IOException(if (cancelled.get()) "Conversion cancelled."
                            else "This file could not be converted on this device. It may use an unsupported format.")
                        ))
                    }
                }
            }
            val builder = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(listener)
            if (!audioOnly) builder.setVideoMimeType(MimeTypes.VIDEO_H264)
            val transformer = builder.build()
            registerTransformer(transformer)
            registerCancel {
                if (cancelled.compareAndSet(false, true)) runCatching { transformer.cancel() }
            }
            continuation.invokeOnCancellation {
                cancelled.set(true)
                runCatching { transformer.cancel() }
            }
            transformer.start(editedBuilder.build(), temp.absolutePath)
            // Progress polling on a background thread; Compose state writes
            // from here are snapshot-safe.
            Thread {
                val holder = androidx.media3.transformer.ProgressHolder()
                while (!finished.get()) {
                    Thread.sleep(400)
                    if (runCatching { transformer.getProgress(holder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED) ==
                        Transformer.PROGRESS_STATE_AVAILABLE
                    ) {
                        onProgress(holder.progress.coerceIn(0, 100) / 100f)
                    }
                }
            }.start()
        }
        if (!temp.isFile || temp.length() == 0L) throw IOException("Conversion produced no output.")
        val sourceName = converterDisplayName(context, source)
        val outputName = sourceName.substringBeforeLast('.', sourceName) +
            "_converted_" + System.currentTimeMillis() + "." + extension
        withContext(Dispatchers.IO) {
            saveToConverterFolder(context, outputName, mime) { output ->
                temp.inputStream().use { it.copyTo(output) }
            }
        }
        return outputName
    } finally {
        temp.delete()
        registerCancel(null)
        registerTransformer(null)
    }
}

/**
 * Decode any supported audio file to a PCM WAV using the platform decoder.
 * (Android has no MP3/OGG/FLAC encoder, so those targets are not offered.)
 */
private fun convertAudioToWav(context: Context, source: Uri): String {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        extractor.setDataSource(context, source, null)
        var trackIndex = -1
        var inputFormat: MediaFormat? = null
        for (index in 0 until extractor.trackCount) {
            val format = extractor.getTrackFormat(index)
            if ((format.getString(MediaFormat.KEY_MIME) ?: "").startsWith("audio/")) {
                trackIndex = index
                inputFormat = format
                break
            }
        }
        if (trackIndex < 0 || inputFormat == null) throw IOException("No audio track found in this file.")
        extractor.selectTrack(trackIndex)
        val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: throw IOException("Unsupported audio format.")
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(inputFormat, null, null, 0)
        codec.start()

        val pcm = java.io.ByteArrayOutputStream()
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        while (!outputDone) {
            if (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(10_000)
                if (inputIndex >= 0) {
                    val inputBuffer = codec.getInputBuffer(inputIndex)
                    val sampleSize = if (inputBuffer == null) -1 else extractor.readSampleData(inputBuffer, 0)
                    if (sampleSize < 0) {
                        codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputDone = true
                    } else {
                        codec.queueInputBuffer(inputIndex, 0, sampleSize, extractor.sampleTime, 0)
                        extractor.advance()
                    }
                }
            }
            val outputIndex = codec.dequeueOutputBuffer(bufferInfo, 10_000)
            when {
                outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    val format = codec.outputFormat
                    sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                }
                outputIndex >= 0 -> {
                    val outputBuffer = codec.getOutputBuffer(outputIndex)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        val chunk = ByteArray(bufferInfo.size)
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        outputBuffer.get(chunk)
                        pcm.write(chunk)
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
        val pcmBytes = pcm.toByteArray()
        if (pcmBytes.isEmpty()) throw IOException("This audio file could not be decoded on this device.")
        val sourceName = converterDisplayName(context, source)
        val outputName = sourceName.substringBeforeLast('.', sourceName) +
            "_converted_" + System.currentTimeMillis() + ".wav"
        saveToConverterFolder(context, outputName, "audio/wav") { output ->
            writeWavHeader(output, pcmBytes.size, sampleRate, channels)
            output.write(pcmBytes)
        }
        return outputName
    } finally {
        runCatching { codec?.stop() }
        runCatching { codec?.release() }
        extractor.release()
    }
}

private fun writeWavHeader(output: java.io.OutputStream, pcmSize: Int, sampleRate: Int, channels: Int) {
    val byteRate = sampleRate * channels * 2
    fun writeIntLE(value: Int) {
        output.write(value and 0xFF); output.write((value shr 8) and 0xFF)
        output.write((value shr 16) and 0xFF); output.write((value shr 24) and 0xFF)
    }
    fun writeShortLE(value: Int) {
        output.write(value and 0xFF); output.write((value shr 8) and 0xFF)
    }
    output.write("RIFF".toByteArray(Charsets.US_ASCII))
    writeIntLE(36 + pcmSize)
    output.write("WAVE".toByteArray(Charsets.US_ASCII))
    output.write("fmt ".toByteArray(Charsets.US_ASCII))
    writeIntLE(16)                 // fmt chunk size
    writeShortLE(1)                // PCM
    writeShortLE(channels)
    writeIntLE(sampleRate)
    writeIntLE(byteRate)
    writeShortLE(channels * 2)     // block align
    writeShortLE(16)               // bits per sample
    output.write("data".toByteArray(Charsets.US_ASCII))
    writeIntLE(pcmSize)
}
