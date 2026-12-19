package com.profilemanager

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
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
import kotlinx.coroutines.withContext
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
    var selectedCategory by remember { mutableStateOf(initialCategory) }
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
                "Exported $name to Downloads/Pro File Manager/Converted."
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
            "Converted $completed images to $format. Files saved in Downloads/Pro File Manager/Converted."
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
                "Exported $name to Downloads/Pro File Manager/Converted."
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
                            "audio" -> mime.startsWith("audio/") || name.substringAfterLast('.', "") in setOf("mp3","wav","aac","m4a","flac","ogg","opus")
                            "video" -> mime.startsWith("video/") || name.substringAfterLast('.', "") in setOf("mp4","mkv","mov","avi","webm","3gp")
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
                                        "audio" -> Icons.Default.AudioFile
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
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = Color(0xFF142B4A),
            tonalElevation = 3.dp
        ) {
            Column(Modifier.fillMaxWidth().padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Surface(shape = MaterialTheme.shapes.large, color = Color.White.copy(alpha = 0.13f)) {
                        Icon(Icons.Default.Transform, null, tint = Color.White, modifier = Modifier.padding(12.dp).size(32.dp))
                    }
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text("CONVERTER CENTER", style = MaterialTheme.typography.labelMedium, color = Color(0xFF9FC7FF))
                        Text("Format Factory Studio", style = MaterialTheme.typography.titleLarge, color = Color.White)
                        Text("Convert • Combine • Extract • Optimize", style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = 0.78f))
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    AssistChip(onClick = { selectedCategory = "All" }, label = { Text("All tools") }, leadingIcon = { Icon(Icons.Default.Apps, null) }, enabled = !working)
                    AssistChip(onClick = { selectedCategory = "All"; }, label = { Text("${exports.size} exports") }, leadingIcon = { Icon(Icons.Default.Folder, null) })
                    if (working) AssistChip(onClick = {}, label = { Text("Working") }, leadingIcon = { Icon(Icons.Default.Sync, null) })
                }
            }
        }
        Text("Conversion categories", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            listOf("Image" to Icons.Default.Image, "PDF" to Icons.Default.PictureAsPdf, "Audio" to Icons.Default.AudioFile).forEach { (category, icon) ->
                Card(Modifier.weight(1f).clickable(enabled = !working) { selectedCategory = category }, colors = CardDefaults.cardColors(containerColor = if (selectedCategory == category) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(vertical = 14.dp, horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(25.dp))
                        Text(category, style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
            Card(Modifier.weight(1f).clickable(enabled = !working) { selectedCategory = "Video" }, colors = CardDefaults.cardColors(containerColor = if (selectedCategory == "Video") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Movie, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp)); Text("Video", style = MaterialTheme.typography.labelLarge)
                }
            }
            Card(Modifier.weight(1f).clickable(enabled = !working) { selectedCategory = "All" }, colors = CardDefaults.cardColors(containerColor = if (selectedCategory == "All") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant)) {
                Row(Modifier.fillMaxWidth().padding(13.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Apps, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp)); Text("All formats", style = MaterialTheme.typography.labelLarge)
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
        if (selectedCategory == "All" || selectedCategory == "Image") ElevatedCard(Modifier.fillMaxWidth()) {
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
                Button(onClick = { exportBatchImagesInternally(imageFormat) }, enabled = batchImages.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert All to $imageFormat") }
                OutlinedButton(onClick = { exportBatchPdfInternally() }, enabled = batchImages.isNotEmpty() && !working, modifier = Modifier.fillMaxWidth()) { Text("Combine Images into PDF") }
            }
        }
        if (selectedCategory == "All" || selectedCategory == "PDF") ElevatedCard(Modifier.fillMaxWidth()) {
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
        if (selectedCategory == "All" || selectedCategory == "Audio") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AudioFile, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Audio Converter", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    AssistChip(onClick = {}, enabled = false, label = { Text("AAC / M4A") })
                }
                Text("Convert supported audio files to AAC audio in an M4A container. Input support depends on Android's installed media decoders.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (audioUri == null) Text("No audio file selected.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(audioName ?: "Selected audio", "AUDIO • " + converterFileSize(context, audioUri!!), onRemove = { audioUri = null; audioName = null })
                OutlinedButton(onClick = { openConverterPicker("audio") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (audioUri == null) "＋ Add Audio File" else "Replace Audio File") }
                Button(onClick = { audioUri?.let { startMediaConversion(context, scope, it, "audio", 1080, { working = it }, { status = it }, { exports = loadConverterExports(context) }, { activeTransformer = it }, { mediaProgress = it }, { activeMediaCancel = it }) } }, enabled = audioUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert to AAC / M4A") }
            }
        }
        if (selectedCategory == "All" || selectedCategory == "Video") ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Movie, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Video Converter", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    AssistChip(onClick = {}, enabled = false, label = { Text("H.264 / MP4") })
                }
                Text("Transcode supported video files to H.264 MP4 with AAC audio where available. Hardware codec availability and source compatibility vary by device.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (videoUri == null) Text("No video file selected.", style = MaterialTheme.typography.bodySmall)
                else SelectedConverterFile(videoName ?: "Selected video", "VIDEO • " + converterFileSize(context, videoUri!!), onRemove = { videoUri = null; videoName = null })
                OutlinedButton(onClick = { openConverterPicker("video") }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text(if (videoUri == null) "＋ Add Video File" else "Replace Video File") }
                Text("Maximum output resolution", style = MaterialTheme.typography.labelMedium)
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf(1080, 720, 480).forEachIndexed { index, size ->
                        SegmentedButton(selected = videoResolution == size, onClick = { videoResolution = size; converterSettings.edit().putInt("video_resolution", size).apply() }, shape = SegmentedButtonDefaults.itemShape(index, 3), enabled = !working) { Text(size.toString() + "p") }
                    }
                }
                Button(onClick = { videoUri?.let { startMediaConversion(context, scope, it, "video", videoResolution, { working = it }, { status = it }, { exports = loadConverterExports(context) }, { activeTransformer = it }, { mediaProgress = it }, { activeMediaCancel = it }) } }, enabled = videoUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert to H.264 MP4") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("In-App Exports", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    Text("${exports.size} files", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text("Downloads/Pro File Manager/Converted", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
        Text("Original files are never overwritten. Exports are saved separately in Downloads/Pro File Manager/Converted.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun saveToConverterFolder(context: Context, name: String, mime: String, writer: (java.io.OutputStream) -> Unit): Uri {
    if (Build.VERSION.SDK_INT >= 29) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/Pro File Manager/Converted")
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
    val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS), "Converted")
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
                        onSuccess = { setStatus("✓ Exported " + it + " to Downloads/Pro File Manager/Converted.") },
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
