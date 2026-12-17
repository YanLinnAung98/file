package com.profilemanager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Transform
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ConverterCenter(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var imageUri by remember { mutableStateOf<Uri?>(null) }
    var pdfUri by remember { mutableStateOf<Uri?>(null) }
    var imageFormat by remember { mutableStateOf("JPEG") }
    var status by remember { mutableStateOf("Choose a conversion task to get started.") }
    var working by remember { mutableStateOf(false) }

    fun runConversion(label: String, block: suspend () -> String) {
        if (working) return
        scope.launch {
            working = true
            status = "$label in progress…"
            status = runCatching { withContext(Dispatchers.IO) { block() } }
                .getOrElse { "Conversion failed: ${it.message ?: "Unsupported or damaged file"}" }
            working = false
        }
    }

    val imagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        imageUri = uri
        if (uri != null) status = "Image selected. Choose an output format and convert."
    }
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pdfUri = uri
        if (uri != null) status = "PDF selected. Convert its first page to an image."
    }
    val jpegSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { target ->
        val source = imageUri
        if (target != null && source != null) runConversion("JPEG conversion") {
            val bitmap = decodeScaledBitmap(context, source)
            try {
                context.contentResolver.openOutputStream(target)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 92, output)) throw IOException("JPEG encoder failed")
                } ?: throw IOException("Cannot create output file")
                "Saved JPEG successfully."
            } finally { bitmap.recycle() }
        }
    }
    val pngSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { target ->
        val source = imageUri
        if (target != null && source != null) runConversion("PNG conversion") {
            val bitmap = decodeScaledBitmap(context, source)
            try {
                context.contentResolver.openOutputStream(target)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("PNG encoder failed")
                } ?: throw IOException("Cannot create output file")
                "Saved PNG successfully."
            } finally { bitmap.recycle() }
        }
    }
    val webpSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/webp")) { target ->
        val source = imageUri
        if (target != null && source != null) runConversion("WEBP conversion") {
            val bitmap = decodeScaledBitmap(context, source)
            try {
                context.contentResolver.openOutputStream(target)?.use { output ->
                    @Suppress("DEPRECATION")
                    if (!bitmap.compress(Bitmap.CompressFormat.WEBP, 88, output)) throw IOException("WEBP encoder failed")
                } ?: throw IOException("Cannot create output file")
                "Saved WEBP successfully."
            } finally { bitmap.recycle() }
        }
    }
    val imagePdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target ->
        val source = imageUri
        if (target != null && source != null) runConversion("Image to PDF") {
            val bitmap = decodeScaledBitmap(context, source)
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create())
                page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                document.finishPage(page)
                context.contentResolver.openOutputStream(target)?.use { document.writeTo(it) }
                    ?: throw IOException("Cannot create PDF output")
                "Saved PDF successfully."
            } finally {
                document.close()
                bitmap.recycle()
            }
        }
    }
    val pngFromPdfSaver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { target ->
        val source = pdfUri
        if (target != null && source != null) runConversion("PDF to image") {
            val bitmap = renderFirstPdfPage(context, source)
            try {
                context.contentResolver.openOutputStream(target)?.use { output ->
                    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) throw IOException("PNG encoder failed")
                } ?: throw IOException("Cannot create image output")
                "Exported PDF page 1 as PNG."
            } finally { bitmap.recycle() }
        }
    }

    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Default.Transform, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
            Spacer(Modifier.width(10.dp))
            Column {
                Text("Converter Center", style = MaterialTheme.typography.headlineSmall)
                Text("Convert files without leaving Pro File Manager.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Image, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Image Converter", style = MaterialTheme.typography.titleMedium)
                }
                Text(if (imageUri == null) "Choose an image to convert to JPEG, PNG, WEBP, or PDF." else "Selected: ${imageUri?.lastPathSegment ?: "Image"}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { imagePicker.launch(arrayOf("image/*")) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("Choose Image") }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    listOf("JPEG", "PNG", "WEBP").forEachIndexed { index, format ->
                        SegmentedButton(selected = imageFormat == format, onClick = { imageFormat = format }, shape = SegmentedButtonDefaults.itemShape(index, 3), enabled = !working) { Text(format) }
                    }
                }
                Button(onClick = {
                    when (imageFormat) {
                        "JPEG" -> jpegSaver.launch("converted.jpg")
                        "PNG" -> pngSaver.launch("converted.png")
                        else -> webpSaver.launch("converted.webp")
                    }
                }, enabled = imageUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert Image") }
                OutlinedButton(onClick = { imagePdfSaver.launch("converted.pdf") }, enabled = imageUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Convert Image to PDF") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.PictureAsPdf, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("PDF Converter", style = MaterialTheme.typography.titleMedium)
                }
                Text(if (pdfUri == null) "Export the first page of a PDF document as PNG." else "Selected: ${pdfUri?.lastPathSegment ?: "PDF"}", style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = { pdfPicker.launch(arrayOf("application/pdf")) }, enabled = !working, modifier = Modifier.fillMaxWidth()) { Text("Choose PDF") }
                Button(onClick = { pngFromPdfSaver.launch("pdf-page-1.png") }, enabled = pdfUri != null && !working, modifier = Modifier.fillMaxWidth()) { Text("Export First Page as PNG") }
            }
        }
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.AudioFile, null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text("Audio Converter", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.weight(1f))
                    AssistChip(onClick = {}, enabled = false, label = { Text("Next stage") })
                }
                Text("Audio format conversion will be added in the next converter stage after the playback engine is stabilized.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(status, style = MaterialTheme.typography.bodyMedium, color = if (status.startsWith("Conversion failed")) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        Text("Original files are never overwritten. Converted files are saved only after you choose a destination.", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private fun decodeScaledBitmap(context: Context, uri: Uri): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        ?: throw IOException("Cannot open image")
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Invalid image")
    var sample = 1
    while (bounds.outWidth / sample > 3000 || bounds.outHeight / sample > 3000) sample *= 2
    val options = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
    return context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Unsupported image format")
}

private fun renderFirstPdfPage(context: Context, uri: Uri): Bitmap {
    val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw IOException("Cannot open PDF")
    descriptor.use { pfd ->
        PdfRenderer(pfd).use { renderer ->
            if (renderer.pageCount < 1) throw IOException("PDF has no pages")
            renderer.openPage(0).use { page ->
                val scale = minOf(2f, 3000f / page.width.coerceAtLeast(1), 3000f / page.height.coerceAtLeast(1))
                val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return bitmap
            }
        }
    }
}
