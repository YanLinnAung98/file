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
import android.os.StatFs
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.effect.ScaleAndRotateTransformation
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.Composition
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.VideoEncoderSettings
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Build as BuildIcon
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

// ---------------------------------------------------------------------------
// Converter Center — no-scroll single-screen UI (Format Factory style).
// Dark slate glassmorphism; the accent colour follows the selected category.
// Only formats this device can really encode are offered: MP4/M4A (Media3
// Transformer), WAV (platform decoder to PCM), JPG/PNG/WebP (Bitmap), and the
// PDF tools below. There is no Android encoder for MKV/WebM/AVI/MP3/FLAC/OGG,
// so those targets are deliberately absent.
// ---------------------------------------------------------------------------

// Converter surfaces follow the app theme (light or dark); only the
// per-category accents below are fixed colours. These getters are read
// only from composables, so they can resolve MaterialTheme each time.
private val CcTextPrimary: Color
    @Composable get() = MaterialTheme.colorScheme.onSurface
private val CcTextSecondary: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
private val CcTextMuted: Color
    @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
private val CcGlass: Color
    @Composable get() = MaterialTheme.colorScheme.surfaceVariant
private val CcBorder: Color
    @Composable get() = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)

private data class ConverterCategoryStyle(
    val name: String,
    val label: String,
    val icon: ImageVector,
    val accent: Color,
    val accent2: Color,
    val accentLight: Color
)

private val converterCategories = listOf(
    ConverterCategoryStyle("Video", "ဗီဒီယို", Icons.Default.Movie,
        Color(0xFF2563EB), Color(0xFF4F46E5), Color(0xFF93C5FD)),
    ConverterCategoryStyle("Audio", "အသံ", Icons.Default.LibraryMusic,
        Color(0xFF9333EA), Color(0xFFC026D3), Color(0xFFD8B4FE)),
    ConverterCategoryStyle("Image", "ပုံ", Icons.Default.Image,
        Color(0xFF047857), Color(0xFF0F766E), Color(0xFF6EE7B7)),
    ConverterCategoryStyle("Docs", "စာရွက်", Icons.Default.Description,
        Color(0xFFB45309), Color(0xFFC2410C), Color(0xFFFCD34D)),
    ConverterCategoryStyle("Tools", "ကိရိယာ", Icons.Default.BuildIcon,
        Color(0xFFE11D48), Color(0xFFDB2777), Color(0xFFFDA4AF))
)

/**
 * One output tile. [picker] is the input kind the drop zone must collect
 * ("videos", "audios", "images" or "pdfs"); every tile is wired to a real
 * conversion in [ConverterCenter]'s convert dispatch.
 */
private data class ConverterTile(
    val id: String,
    val title: String,
    val subtitle: String,
    val icon: ImageVector,
    val picker: String,
    val hint: String,
    val minFiles: Int = 1,
    val qualityApplies: Boolean = true
)

private fun converterTilesFor(category: String): List<ConverterTile> = when (category) {
    "Audio" -> listOf(
        ConverterTile("a_m4a", "M4A", "AAC • အသံဖိုင်", Icons.Default.AudioFile, "audios",
            "Audio ဖိုင်များ ရွေးပါ (batch ရပါတယ်)"),
        ConverterTile("a_m4a_high", "M4A High", "192 kbps • အရည်မြင့်", Icons.Default.LibraryMusic, "audios",
            "Audio ဖိုင်များ ရွေးပါ — 192 kbps ဖြင့် ပြောင်းမည်"),
        ConverterTile("a_m4a_small", "M4A Small", "64 kbps • ဖိုင်သေး", Icons.Default.MusicNote, "audios",
            "Audio ဖိုင်များ ရွေးပါ — 64 kbps ဖြင့် ဖိုင်ချုံ့မည်"),
        ConverterTile("a_wav", "WAV", "Lossless • ဖိုင်ကြီး", Icons.Default.GraphicEq, "audios",
            "Audio ဖိုင်များ ရွေးပါ — WAV lossless ပြောင်းမည်", qualityApplies = false),
        ConverterTile("a_extract", "Extract M4A", "Video မှ အသံထုတ်", Icons.Default.Movie, "videos",
            "Video ဖိုင်များ ရွေးပါ — အသံချည်း M4A ထုတ်မည်"),
        ConverterTile("a_wav_extract", "Extract WAV", "Video မှ အသံ WAV", Icons.Default.VolumeUp, "videos",
            "Video ဖိုင်များ ရွေးပါ — အသံချည်း WAV ထုတ်မည်", qualityApplies = false)
    )
    "Image" -> listOf(
        ConverterTile("i_jpg", "JPG", "Photo • ဖိုင်သေး", Icons.Default.Image, "images",
            "ဓာတ်ပုံများ ရွေးပါ (batch ရပါတယ်)"),
        ConverterTile("i_png", "PNG", "Lossless • အရည်မကျ", Icons.Default.Layers, "images",
            "ဓာတ်ပုံများ ရွေးပါ — PNG lossless ပြောင်းမည်", qualityApplies = false),
        ConverterTile("i_webp", "WebP", "Web • အသေးဆုံး", Icons.Default.FlashOn, "images",
            "ဓာတ်ပုံများ ရွေးပါ — WebP ပြောင်းမည်"),
        ConverterTile("i_pdf", "PDF", "ပုံတစ်ပုံ PDF တစ်ခု", Icons.Default.PictureAsPdf, "images",
            "ဓာတ်ပုံများ ရွေးပါ — ပုံတိုင်း PDF တစ်ခုစီ ဖြစ်မည်", qualityApplies = false),
        ConverterTile("i_jpg_small", "JPG Small", "1200px • ချုံ့ပြီး", Icons.Default.Compress, "images",
            "ဓာတ်ပုံများ ရွေးပါ — 1200px အထိ ချုံ့၍ JPG ပြောင်းမည်"),
        ConverterTile("i_images_pdf", "Images→PDF", "ပုံအားလုံး PDF တစ်ခု", Icons.Default.PhotoLibrary, "images",
            "ဓာတ်ပုံများ ရွေးပါ — အားလုံးပေါင်း PDF တစ်ခု ဖြစ်မည်", qualityApplies = false)
    )
    "Docs" -> listOf(
        ConverterTile("d_merge", "Merge PDF", "PDF များ ပေါင်းမည်", Icons.Default.Layers, "pdfs",
            "PDF အနည်းဆုံး ၂ ဖိုင် ရွေးပါ — စာမျက်နှာများ ပုံဖြစ်သွားမည် (pages become images)", minFiles = 2),
        ConverterTile("d_zip", "Pages ZIP", "စာမျက်နှာ PNG များ", Icons.Default.FolderZip, "pdfs",
            "PDF ဖိုင်များ ရွေးပါ — စာမျက်နှာတိုင်း PNG (ZIP) ထုတ်မည်"),
        ConverterTile("d_range", "Page Range", "ရွေးထားသော စာမျက်နှာ", Icons.Default.Description, "pdfs",
            "PDF ရွေးပြီး Settings ထဲတွင် page range (ဥပမာ 1-3, 5) သတ်မှတ်ပါ — စာမျက်နှာများ ပုံဖြစ်သွားမည် (pages become images)"),
        ConverterTile("d_first", "First Page", "ပထမစာမျက်နှာ PNG", Icons.Default.Image, "pdfs",
            "PDF ဖိုင်များ ရွေးပါ — ပထမစာမျက်နှာ PNG ထုတ်မည်"),
        ConverterTile("d_image_pdf", "Image→PDF", "ပုံတစ်ပုံ PDF တစ်ခု", Icons.Default.PictureAsPdf, "images",
            "ဓာတ်ပုံများ ရွေးပါ — ပုံတိုင်း PDF တစ်ခုစီ ဖြစ်မည်", qualityApplies = false),
        ConverterTile("d_images_pdf", "Images→PDF", "ပုံအားလုံး PDF တစ်ခု", Icons.Default.PhotoLibrary, "images",
            "ဓာတ်ပုံများ ရွေးပါ — အားလုံးပေါင်း PDF တစ်ခု ဖြစ်မည်", qualityApplies = false)
    )
    "Tools" -> listOf(
        ConverterTile("t_compress", "Compress", "Video ဆိုဒ်ချုံ့", Icons.Default.Compress, "videos",
            "Video ဖိုင်များ ရွေးပါ — 480p ဖြင့် ဆိုဒ်ချုံ့မည်"),
        ConverterTile("t_extract", "Extract", "အသံထုတ် M4A", Icons.Default.AudioFile, "videos",
            "Video ဖိုင်များ ရွေးပါ — အသံချည်း M4A ထုတ်မည်"),
        ConverterTile("t_merge", "Merge", "PDF ဖိုင်ပေါင်း", Icons.Default.Layers, "pdfs",
            "PDF အနည်းဆုံး ၂ ဖိုင် ရွေးပါ — စာမျက်နှာများ ပုံဖြစ်သွားမည် (pages become images)", minFiles = 2),
        ConverterTile("t_split", "Split", "စာမျက်နှာ PNG ခွဲ", Icons.Default.FolderZip, "pdfs",
            "PDF ဖိုင်များ ရွေးပါ — စာမျက်နှာတိုင်း PNG (ZIP) ခွဲထုတ်မည်"),
        ConverterTile("t_resize", "Resize", "ပုံအရွယ်ချုံ့ JPG", Icons.Default.Crop, "images",
            "ဓာတ်ပုံများ ရွေးပါ — Quality အလိုက် 1200/1600/2048px ချုံ့မည်"),
        ConverterTile("t_rotate", "Rotate", "ပုံလှည့် JPG", Icons.Default.ScreenRotation, "images",
            "ဓာတ်ပုံများ ရွေးပါ — 90° လှည့်၍ JPG ထုတ်မည် (Settings တွင် ထောင့်ပြောင်းနိုင်သည်)")
    )
    else -> listOf( // Video
        ConverterTile("v1080", "MP4 1080p", "အကောင်းဆုံး အရည်", Icons.Default.Movie, "videos",
            "Video ဖိုင်များ ရွေးပါ (batch ရပါတယ်)"),
        ConverterTile("v720", "MP4 720p", "မျှတသော အရည်", Icons.Default.VideoLibrary, "videos",
            "Video ဖိုင်များ ရွေးပါ (batch ရပါတယ်)"),
        ConverterTile("v480", "MP4 480p", "ဖိုင်သေး", Icons.Default.Smartphone, "videos",
            "Video ဖိုင်များ ရွေးပါ (batch ရပါတယ်)"),
        ConverterTile("vorig", "MP4 Orig.", "မူရင်း resolution", Icons.Default.PlayCircleFilled, "videos",
            "Video ဖိုင်များ ရွေးပါ — resolution မချုံ့ဘဲ MP4 ပြောင်းမည်"),
        ConverterTile("vsmall", "MP4 Small", "480p • အသေးဆုံး", Icons.Default.Compress, "videos",
            "Video ဖိုင်များ ရွေးပါ — 480p + bitrate နိမ့်ဖြင့် အသေးဆုံး ချုံ့မည်"),
        ConverterTile("vextract", "Extract M4A", "Video မှ အသံထုတ်", Icons.Default.AudioFile, "videos",
            "Video ဖိုင်များ ရွေးပါ — အသံချည်း M4A ထုတ်မည်")
    )
}

/** Quality tier ("Low"/"Medium"/"High") → real encoder parameters. */
private fun qualityFactor(tier: String): Float = when (tier) {
    "Low" -> 0.55f
    "High" -> 1.6f
    else -> 1f
}

private fun videoBitrateFor(resolutionCap: Int, small: Boolean, tier: String): Int {
    val base = when {
        small -> 700_000
        resolutionCap >= 4000 -> 10_000_000
        resolutionCap >= 1080 -> 8_000_000
        resolutionCap >= 720 -> 4_000_000
        else -> 1_500_000
    }
    return (base * qualityFactor(tier)).toInt().coerceIn(300_000, 20_000_000)
}

private fun audioBitrateFor(baseKbps: Int, tier: String): Int =
    (baseKbps * 1000 * when (tier) { "Low" -> 0.5f; "High" -> 2f; else -> 1f })
        .toInt().coerceIn(32_000, 256_000)

private fun imageQualityFor(tier: String, small: Boolean): Int = when {
    small -> when (tier) { "Low" -> 55; "High" -> 85; else -> 70 }
    else -> when (tier) { "Low" -> 65; "High" -> 97; else -> 85 }
}

/** PDF page render scale for a quality tier (base = previous fixed scale). */
private fun docsRenderScale(tier: String, base: Float): Float = base * when (tier) {
    "Low" -> 0.66f
    "High" -> 1.33f
    else -> 1f
}

@Composable
private fun Modifier.ccGlass(shape: RoundedCornerShape, alpha: Float = 0.55f): Modifier =
    this.clip(shape).background(CcGlass.copy(alpha = alpha)).border(1.dp, CcBorder, shape)

@Composable
private fun ConverterFormatTile(
    tile: ConverterTile,
    selected: Boolean,
    style: ConverterCategoryStyle,
    enabled: Boolean,
    modifier: Modifier = Modifier,
    showSubtitle: Boolean = true,
    onClick: () -> Unit
) {
    // Light pastel accents read well on dark surfaces only; on a light
    // theme the darker accent stop is used for icons/text instead.
    val accentText = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        style.accentLight
    } else {
        style.accent
    }
    val shape = RoundedCornerShape(16.dp)
    Box(
        modifier
            .clip(shape)
            .background(if (selected) style.accent.copy(alpha = 0.16f) else CcGlass.copy(alpha = 0.55f))
            .border(
                if (selected) 1.5.dp else 1.dp,
                if (selected) style.accent.copy(alpha = 0.75f) else CcBorder,
                shape
            )
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        if (selected) {
            Icon(
                Icons.Default.CheckCircle, null, tint = accentText,
                modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(15.dp)
            )
        }
        Column(
            Modifier.fillMaxSize().padding(horizontal = 6.dp, vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Icon(
                tile.icon, null,
                tint = if (selected) accentText else CcTextSecondary,
                modifier = Modifier.size(24.dp)
            )
            Spacer(Modifier.height(6.dp))
            Text(
                tile.title, color = CcTextPrimary, fontSize = 13.sp,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (showSubtitle) {
                Text(
                    tile.subtitle, color = CcTextSecondary, fontSize = 9.5.sp,
                    maxLines = 2, textAlign = TextAlign.Center, lineHeight = 12.sp
                )
            }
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

private suspend fun mergePdfDocuments(
    context: Context,
    sources: List<Uri>,
    renderScale: Float = 1.5f,
    isCancelled: () -> Boolean = { false }
): String = withContext(Dispatchers.IO) {
    if (sources.size < 2) throw IOException("Select at least two PDF files.")
    val document = PdfDocument()
    try {
        var pageNumber = 0
        sources.forEach { uri ->
            if (isCancelled()) throw IOException("Conversion cancelled.")
            withOpenPdf(context, uri) { renderer ->
                if (pageNumber + renderer.pageCount > 200) throw IOException("Merged PDF exceeds the 200-page safety limit.")
                for (index in 0 until renderer.pageCount) {
                    if (isCancelled()) throw IOException("Conversion cancelled.")
                    renderer.openPage(index).use { page ->
                        val cap = 1200f * renderScale
                        val scale = minOf(renderScale, cap / page.width.coerceAtLeast(1), cap / page.height.coerceAtLeast(1))
                        val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                        try {
                            Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                            pageNumber++
                            // Page size stays the original page size in
                            // points; the rendered bitmap is scaled into
                            // it (pages become images — disclosed in UI).
                            val outPage = document.startPage(
                                PdfDocument.PageInfo.Builder(page.width, page.height, pageNumber).create()
                            )
                            outPage.canvas.drawBitmap(
                                bitmap, null,
                                android.graphics.RectF(0f, 0f, page.width.toFloat(), page.height.toFloat()),
                                android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                            )
                            document.finishPage(outPage)
                        } finally { bitmap.recycle() }
                    }
                }
            }
        }
        if (isCancelled()) throw IOException("Conversion cancelled.")
        val name = "merged_${System.currentTimeMillis()}.pdf"
        saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
        "Merged ${sources.size} PDFs (${pageNumber} pages) into ${name}."
    } finally { document.close() }
}

/** Convert one image to JPG/PNG/WebP in the Exports hub; returns file name. */
private fun convertImageFile(
    context: Context,
    uri: Uri,
    format: String,
    quality: Int,
    maxDimension: Int,
    rotationDegrees: Int,
    flipHorizontal: Boolean,
    isCancelled: () -> Boolean = { false }
): String {
    val ext = if (format == "JPEG") "jpg" else format.lowercase()
    val mime = when (format) { "JPEG" -> "image/jpeg"; "PNG" -> "image/png"; else -> "image/webp" }
    if (isCancelled()) throw IOException("Conversion cancelled.")
    val original = decodeScaledBitmap(context, uri, maxDimension)
    val transformed = transformConverterImage(original, rotationDegrees, flipHorizontal)
    // JPG has no transparency: flatten onto a white matte instead of
    // letting the encoder turn transparent pixels black.
    val bitmap = if (format == "JPEG" && transformed.hasAlpha()) {
        Bitmap.createBitmap(transformed.width, transformed.height, Bitmap.Config.ARGB_8888).also { matte ->
            Canvas(matte).apply {
                drawColor(android.graphics.Color.WHITE)
                drawBitmap(transformed, 0f, 0f, null)
            }
        }
    } else {
        transformed
    }
    try {
        if (isCancelled()) throw IOException("Conversion cancelled.")
        val name = converterDisplayName(context, uri).substringBeforeLast('.') +
            "_converted_" + System.currentTimeMillis() + "." + ext
        saveToConverterFolder(context, name, mime) { output ->
            val compression = when (format) {
                "JPEG" -> Bitmap.CompressFormat.JPEG
                "PNG" -> Bitmap.CompressFormat.PNG
                else -> Bitmap.CompressFormat.WEBP
            }
            @Suppress("DEPRECATION")
            if (!bitmap.compress(compression, if (format == "PNG") 100 else quality, output))
                throw IOException("$format encoder failed")
        }
        return name
    } finally {
        if (bitmap !== transformed) bitmap.recycle()
        if (transformed !== original) transformed.recycle()
        original.recycle()
    }
}

/** One image → one PDF in the Exports hub; returns file name. */
private fun convertImageToPdfFile(
    context: Context, uri: Uri, maxDimension: Int,
    isCancelled: () -> Boolean = { false }
): String {
    if (isCancelled()) throw IOException("Conversion cancelled.")
    val bitmap = decodeScaledBitmap(context, uri, maxDimension)
    val document = PdfDocument()
    try {
        document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, 1).create()).also { page ->
            page.canvas.drawBitmap(bitmap, 0f, 0f, null)
            document.finishPage(page)
        }
        val name = converterDisplayName(context, uri).substringBeforeLast('.') +
            "_" + System.currentTimeMillis() + ".pdf"
        saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
        return name
    } finally { document.close(); bitmap.recycle() }
}

/** All images → one multi-page PDF in the Exports hub; returns a summary. */
private fun combineImagesToPdf(
    context: Context, sources: List<Uri>, maxDimension: Int,
    isCancelled: () -> Boolean = { false }
): String {
    if (sources.isEmpty()) throw IOException("Select at least one image.")
    if (sources.size > 100) throw IOException("For reliability, combine no more than 100 images per PDF.")
    val document = PdfDocument()
    try {
        sources.forEachIndexed { index, uri ->
            if (isCancelled()) throw IOException("Conversion cancelled.")
            val bitmap = decodeScaledBitmap(context, uri, maxDimension)
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(bitmap.width, bitmap.height, index + 1).create())
                page.canvas.drawBitmap(bitmap, 0f, 0f, null)
                document.finishPage(page)
            } finally { bitmap.recycle() }
        }
        if (isCancelled()) throw IOException("Conversion cancelled.")
        val name = "images_${System.currentTimeMillis()}.pdf"
        saveToConverterFolder(context, name, "application/pdf") { document.writeTo(it) }
        return "Combined ${sources.size} images into $name."
    } finally { document.close() }
}

/** All pages of one PDF → PNG files in a ZIP in the Exports hub. */
private fun exportPdfPagesZipFile(
    context: Context, source: Uri, renderScale: Float,
    isCancelled: () -> Boolean = { false }
): String {
    val name = "pdf_pages_${System.currentTimeMillis()}.zip"
    saveToConverterFolder(context, name, "application/zip") { raw ->
        ZipOutputStream(raw).use { zip ->
            withOpenPdf(context, source) { renderer ->
                if (renderer.pageCount > 300) throw IOException("PDF exceeds the 300-page safety limit.")
                for (index in 0 until renderer.pageCount) {
                    if (isCancelled()) throw IOException("Conversion cancelled.")
                    renderer.openPage(index).use { page ->
                        val cap = 1200f * renderScale
                        val scale = minOf(renderScale, cap / page.width.coerceAtLeast(1), cap / page.height.coerceAtLeast(1))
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
    return name
}

/** First page of one PDF → PNG in the Exports hub; returns file name. */
private fun exportPdfFirstPageFile(
    context: Context, source: Uri, renderScale: Float,
    isCancelled: () -> Boolean = { false }
): String {
    if (isCancelled()) throw IOException("Conversion cancelled.")
    val bitmap = renderPdfPage(context, source, 0, renderScale)
    try {
        val name = "pdf_page_1_${System.currentTimeMillis()}.png"
        saveToConverterFolder(context, name, "image/png") {
            if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) throw IOException("PNG encoder failed")
        }
        return name
    } finally { bitmap.recycle() }
}

private data class ConverterExport(val name: String, val uri: String)

@OptIn(ExperimentalMaterial3Api::class, UnstableApi::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun ConverterCenter(modifier: Modifier = Modifier, initialCategory: String = "All") {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val converterSettings = remember(context) { context.getSharedPreferences("converter_settings", Context.MODE_PRIVATE) }

    var selectedCategory by remember {
        mutableStateOf(
            when (initialCategory) {
                "Video" -> "Video"; "Audio" -> "Audio"
                "Image", "Picture" -> "Image"
                "PDF", "Docs" -> "Docs"; "Tools" -> "Tools"
                else -> "Video"
            }
        )
    }
    var tileByCategory by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var selectedTileId by remember {
        mutableStateOf(
            when (selectedCategory) {
                "Image" -> when (converterSettings.getString("image_format", "JPEG")) {
                    "PNG" -> "i_png"; "WEBP" -> "i_webp"; else -> "i_jpg"
                }
                "Video" -> when (converterSettings.getInt("video_resolution", 1080)) {
                    720 -> "v720"; 480 -> "v480"; else -> "v1080"
                }
                else -> converterTilesFor(selectedCategory).first().id
            }
        )
    }
    var qualityTier by remember {
        mutableStateOf(
            converterSettings.getString("quality_tier", null)
                ?.takeIf { it in setOf("Low", "Medium", "High") }
                ?: when {
                    converterSettings.getFloat("jpeg_quality", 85f) >= 90f -> "High"
                    converterSettings.getFloat("jpeg_quality", 85f) <= 70f -> "Low"
                    else -> "Medium"
                }
        )
    }
    var status by remember { mutableStateOf("Ready • အဆင်သင့်ဖြစ်ပါပြီ — ဖိုင်ရွေးပြီး Convert နှိပ်ပါ") }
    var working by remember { mutableStateOf(false) }
    var cancellableWorking by remember { mutableStateOf(false) }
    var queueCancelled by remember { mutableStateOf(false) }
    var exports by remember { mutableStateOf<List<ConverterExport>>(emptyList()) }
    var convertJobs by remember { mutableStateOf<List<ConvertJob>>(emptyList()) }
    var nextJobId by remember { mutableIntStateOf(1) }
    var activeTransformer by remember { mutableStateOf<Transformer?>(null) }
    var activeMediaCancel by remember { mutableStateOf<(() -> Unit)?>(null) }
    var mediaProgress by remember { mutableFloatStateOf(0f) }
    var showQueue by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    var showExports by remember { mutableStateOf(false) }
    var exportDeleteTarget by remember { mutableStateOf<ConverterExport?>(null) }

    // Export history is file/prefs IO: load it off the main thread.
    LaunchedEffect(Unit) {
        exports = withContext(Dispatchers.IO) { loadConverterExports(context) }
    }

    // Selections per input kind. The drop zone always collects a batch
    // (multi-select); single-file states keep the first pick for reference.
    var batchVideo by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchVideoNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchAudio by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchAudioNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchImages by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchImageNames by remember { mutableStateOf<List<String>>(emptyList()) }
    var batchPdfUris by remember { mutableStateOf<List<Uri>>(emptyList()) }
    var batchPdfNames by remember { mutableStateOf<List<String>>(emptyList()) }

    // Image / PDF options (edited in the settings dialog).
    var maxImageDimension by remember { mutableIntStateOf(converterSettings.getInt("max_image_dimension", 3000).let { if (it in setOf(1200, 1600, 2048, 3000)) it else 3000 }) }
    var rotationDegrees by remember { mutableIntStateOf(converterSettings.getInt("rotation_degrees", 0).let { if (it in setOf(0, 90, 180, 270)) it else 0 }) }
    var flipHorizontal by remember { mutableStateOf(converterSettings.getBoolean("flip_horizontal", false)) }
    var pdfPageRange by remember { mutableStateOf(converterSettings.getString("pdf_page_range", "1-3") ?: "1-3") }

    val style = converterCategories.first { it.name == selectedCategory }
    // Readable accent for text/icons in the current app theme.
    val accentText = if (MaterialTheme.colorScheme.background.luminance() < 0.5f) {
        style.accentLight
    } else {
        style.accent
    }
    val tiles = converterTilesFor(selectedCategory)
    val selectedTile = tiles.firstOrNull { it.id == selectedTileId } ?: tiles.first()

    fun selectedUris(tile: ConverterTile): List<Uri> = when (tile.picker) {
        "videos" -> batchVideo
        "audios" -> batchAudio
        "images" -> batchImages
        else -> batchPdfUris
    }

    fun selectedNames(tile: ConverterTile): List<String> = when (tile.picker) {
        "videos" -> batchVideoNames
        "audios" -> batchAudioNames
        "images" -> batchImageNames
        else -> batchPdfNames
    }

    fun clearSelection(picker: String) {
        when (picker) {
            "videos" -> { batchVideo = emptyList(); batchVideoNames = emptyList() }
            "audios" -> { batchAudio = emptyList(); batchAudioNames = emptyList() }
            "images" -> { batchImages = emptyList(); batchImageNames = emptyList() }
            else -> { batchPdfUris = emptyList(); batchPdfNames = emptyList() }
        }
    }

    fun selectTile(tile: ConverterTile) {
        selectedTileId = tile.id
        tileByCategory = tileByCategory + (selectedCategory to tile.id)
        // Keep the legacy persisted preferences in step with the tile.
        when (tile.id) {
            "v1080" -> converterSettings.edit().putInt("video_resolution", 1080).apply()
            "v720" -> converterSettings.edit().putInt("video_resolution", 720).apply()
            "v480", "vsmall", "t_compress" -> converterSettings.edit().putInt("video_resolution", 480).apply()
            "i_jpg", "i_jpg_small" -> converterSettings.edit().putString("image_format", "JPEG").apply()
            "i_png" -> converterSettings.edit().putString("image_format", "PNG").apply()
            "i_webp" -> converterSettings.edit().putString("image_format", "WEBP").apply()
        }
        status = if (tile.qualityApplies) "${tile.title} • ${tile.hint}"
            else "${tile.title} • ${tile.hint} (Quality pill မသက်ရောက်ပါ — lossless/fixed)"
    }

    fun selectCategory(category: String) {
        selectedCategory = category
        val remembered = tileByCategory[category]
        val categoryTiles = converterTilesFor(category)
        selectedTileId = categoryTiles.firstOrNull { it.id == remembered }?.id
            ?: categoryTiles.first().id
        val tile = categoryTiles.first { it.id == selectedTileId }
        status = "${tile.title} • ${tile.hint}"
    }

    fun selectQuality(tier: String) {
        qualityTier = tier
        converterSettings.edit()
            .putString("quality_tier", tier)
            .putFloat("jpeg_quality", imageQualityFor(tier, small = false).toFloat())
            .apply()
        val tile = selectedTile
        status = if (!tile.qualityApplies) {
            "${tile.title} • Quality pill မသက်ရောက်ပါ (lossless/fixed output)"
        } else when (tile.id) {
            "a_m4a", "a_m4a_high", "a_m4a_small" -> {
                val baseKbps = when (tile.id) { "a_m4a_high" -> 192; "a_m4a_small" -> 64; else -> 128 }
                "${tile.title} • Quality $tier = ${audioBitrateFor(baseKbps, tier) / 1000} kbps"
            }
            "vextract", "a_extract", "t_extract" ->
                "${tile.title} • Quality $tier = ${audioBitrateFor(128, tier) / 1000} kbps"
            "v1080", "v720", "v480", "vorig", "vsmall", "t_compress" -> {
                val cap = when (tile.id) { "v1080" -> 1080; "v720" -> 720; "vorig" -> 100_000; else -> 480 }
                val small = tile.id == "vsmall" || tile.id == "t_compress"
                "${tile.title} • Quality $tier = video ${videoBitrateFor(cap, small, tier) / 1000} kbps"
            }
            "i_jpg", "i_webp", "i_jpg_small", "t_rotate" ->
                "${tile.title} • Quality $tier = ${imageQualityFor(tier, tile.id == "i_jpg_small")}% encoder quality"
            "t_resize" -> "${tile.title} • Quality $tier = ${when (tier) { "Low" -> 1200; "High" -> 2048; else -> 1600 }}px"
            else -> "${tile.title} • Quality $tier (PDF render scale ${docsRenderScale(tier, 2f)}x)"
        }
    }

    fun friendlyError(error: Throwable): String {
        // Map to short user messages only: raw exception text can carry
        // codec names, content URIs and file paths, so it is never shown.
        val rootCause = generateSequence(error) { it.cause }.last()
        val message = rootCause.message.orEmpty()
        return when {
            rootCause is kotlinx.coroutines.CancellationException ||
                message.contains("cancel", ignoreCase = true) -> "Cancelled."
            rootCause is SecurityException ||
                message.contains("permission", ignoreCase = true) ->
                "Permission denied. Please allow storage access and try again."
            message.contains("no space", ignoreCase = true) ||
                message.contains("not enough space", ignoreCase = true) ->
                "Not enough storage space. Free some space and try again."
            // Page-range errors are authored in PdfPageRange.kt and are
            // exactly what the user must see to fix the range.
            message.startsWith("Page range") && message.contains("outside") ||
                message.startsWith("Invalid page") ||
                message.startsWith("A single export is limited") ||
                message.startsWith("Use page ranges") ||
                message.startsWith("Enter at least one page") ||
                message.startsWith("PDF contains no pages") ->
                "$message — Settings တွင် page range ပြင်ပါ (ဥပမာ 1-3, 5)"
            // Known-safe messages authored above (no paths/codec detail).
            message.startsWith("Select at least") ||
                message.startsWith("For reliability") ||
                message.contains("safety limit") ||
                message == "No audio track found in this file." ||
                message == "PDF page does not exist" ||
                message == "Conversion produced no output." -> message
            message.contains("encoder failed", ignoreCase = true) ->
                "This device could not encode that format. Please try another format."
            message.contains("unsupported", ignoreCase = true) ||
                message.contains("could not be converted", ignoreCase = true) ||
                message.contains("could not be decoded", ignoreCase = true) ->
                "This file could not be converted on this device. It may use an unsupported format."
            message.contains("cannot open", ignoreCase = true) ||
                message.contains("invalid image", ignoreCase = true) ||
                message.contains("cannot render", ignoreCase = true) ||
                message.contains("cannot create", ignoreCase = true) ||
                message.contains("cannot publish", ignoreCase = true) ->
                "This file could not be opened. It may be damaged or unsupported."
            message.contains("too large", ignoreCase = true) ->
                "This file is too large to convert on this device."
            else -> "Conversion failed. Please try another file."
        }
    }

    /**
     * One-shot conversion (merge / combine) that produces a single output.
     * Cancellable: [block] receives a cooperative cancellation check it
     * must poll in its page/image loops; the Convert button becomes Cancel.
     */
    fun runConversion(label: String, block: suspend (() -> Boolean) -> String) {
        if (working) return
        // Set synchronously (before launch) so a rapid second tap cannot
        // start a duplicate conversion; clear stale queue progress too.
        working = true
        cancellableWorking = true
        queueCancelled = false
        convertJobs = emptyList()
        mediaProgress = 0f
        status = "$label in progress… လုပ်ဆောင်နေသည် (Cancel နှိပ်၍ ရပ်နိုင်သည်)"
        scope.launch {
            try {
                val result = runCatching {
                    withContext(Dispatchers.IO) { block { queueCancelled } }
                }
                status = when {
                    queueCancelled ->
                        "Cancelled • ရပ်လိုက်ပါပြီ — no output was saved " +
                            "(cancel arrived after the final page: an output may already exist in Exports)."
                    else -> result.fold(
                        onSuccess = { "✓ $it" },
                        onFailure = { "Conversion failed: ${friendlyError(it)}" }
                    )
                }
                exports = withContext(Dispatchers.IO) { loadConverterExports(context) }
            } finally {
                working = false
                cancellableWorking = false
            }
        }
    }

    fun updateJob(id: Int, transform: (ConvertJob) -> ConvertJob) {
        convertJobs = convertJobs.map { if (it.id == id) transform(it) else it }
    }

    /** Run batch jobs one by one; one bad file never stops the queue. */
    fun runConvertQueue(items: List<Pair<Uri, String>>, targetLabel: String, convert: suspend (Uri, (Float) -> Unit) -> String) {
        if (working || items.isEmpty()) return
        val jobs = items.map { (_, name) -> ConvertJob(nextJobId++, name, targetLabel, "Waiting", 0f, "") }
        convertJobs = jobs
        queueCancelled = false
        // Synchronous, before launch, to block double-start on rapid taps.
        working = true
        cancellableWorking = true
        scope.launch {
          try {
            var done = 0
            var failed = 0
            var cancelled = 0
            items.forEachIndexed { index, (uri, _) ->
                val job = jobs[index]
                if (queueCancelled) {
                    cancelled++
                    updateJob(job.id) { it.copy(state = "Cancelled", progress = 0f, message = "Skipped — queue cancelled") }
                    return@forEachIndexed
                }
                updateJob(job.id) { it.copy(state = "Converting", progress = 0f) }
                mediaProgress = 0f
                status = "Converting ${index + 1}/${items.size} → $targetLabel …"
                val result = runCatching {
                    convert(uri) { progress ->
                        mediaProgress = progress
                        updateJob(job.id) { it.copy(progress = progress) }
                    }
                }
                result.fold(
                    onSuccess = { output ->
                        if (queueCancelled) {
                            cancelled++
                            updateJob(job.id) {
                                it.copy(
                                    state = "Cancelled", progress = 0f,
                                    message = "Cancelled by user (this file may already have been saved: $output)"
                                )
                            }
                        } else {
                            done++
                            updateJob(job.id) { it.copy(state = "Done", progress = 1f, message = output) }
                        }
                    },
                    onFailure = { error ->
                        if (queueCancelled) {
                            cancelled++
                            updateJob(job.id) { it.copy(state = "Cancelled", progress = 0f, message = "Cancelled by user") }
                        } else {
                            failed++
                            updateJob(job.id) {
                                it.copy(state = "Failed", progress = 0f, message = friendlyError(error))
                            }
                        }
                    }
                )
            }
            status = when {
                cancelled > 0 -> "Queue cancelled: $done converted, $cancelled cancelled" +
                    (if (failed > 0) ", $failed failed" else "") + ". ရပ်လိုက်ပါပြီ"
                failed > 0 -> "Queue finished: $done converted, $failed failed (queue ကို နှိပ်၍ ကြည့်ပါ). Outputs are in the Exports hub."
                else -> "✓ Queue finished: $done converted to $targetLabel. Exports hub တွင် သိမ်းထားပါပြီ"
            }
            exports = withContext(Dispatchers.IO) { loadConverterExports(context) }
            mediaProgress = 0f
          } finally {
            working = false
            cancellableWorking = false
          }
        }
    }

    fun cancelQueue() {
        queueCancelled = true
        activeMediaCancel?.invoke() ?: activeTransformer?.cancel()
        status = "Cancelling… current file/page may finish, the rest will be skipped • ရပ်နေသည်"
    }

    // --- In-app file picker (storage tree already granted to the app) ---
    var converterPickerOpen by remember { mutableStateOf(false) }
    var converterPickerCategory by remember { mutableStateOf("videos") }
    var converterPickerFolder by remember { mutableStateOf<DocumentFile?>(null) }
    var converterPickerRoot by remember { mutableStateOf<DocumentFile?>(null) }
    var converterPickerItems by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var converterPickerSelected by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var converterPickerLoading by remember { mutableStateOf(false) }

    fun openConverterPicker(category: String) {
        converterPickerCategory = category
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

    fun applyConverterPickerSelection(picked: List<Uri>) {
        // Merge with files already chosen so reopening the picker adds to
        // the batch instead of silently discarding the earlier selection.
        val existing = when (converterPickerCategory) {
            "videos" -> batchVideo
            "audios" -> batchAudio
            "images" -> batchImages
            else -> batchPdfUris
        }
        val uris = (existing + picked).distinct()
        val names = uris.map { converterDisplayName(context, it) }
        when (converterPickerCategory) {
            "videos" -> { batchVideo = uris; batchVideoNames = names }
            "audios" -> { batchAudio = uris; batchAudioNames = names }
            "images" -> { batchImages = uris; batchImageNames = names }
            else -> { batchPdfUris = uris; batchPdfNames = names }
        }
        if (uris.isNotEmpty()) {
            status = "${uris.size} file(s) ready • ${selectedTile.title} အတွက် အဆင်သင့် — Convert နှိပ်ပါ"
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
                            "images" -> mime.startsWith("image/") || name.substringAfterLast('.', "") in setOf("jpg","jpeg","png","gif","webp","bmp","heic")
                            "pdfs" -> mime == "application/pdf" || name.endsWith(".pdf")
                            "audios" -> mime.startsWith("audio/") || name.substringAfterLast('.', "") in setOf("mp3","wav","aac","m4a","flac","ogg","opus")
                            "videos" -> mime.startsWith("video/") || name.substringAfterLast('.', "") in setOf("mp4","mkv","mov","avi","webm","3gp")
                            else -> true
                        }
                    }
                }.sortedWith(compareBy<DocumentFile> { !it.isDirectory }.thenBy { it.name?.lowercase().orEmpty() }) }.getOrDefault(emptyList())
            }
            converterPickerLoading = false
        }
    }

    /** Convert Now dispatch — every tile id maps to a real engine call. */
    fun convertNow() {
        if (working) return
        val tile = selectedTile
        val uris = selectedUris(tile)
        if (uris.size < tile.minFiles) {
            status = if (tile.minFiles > 1)
                "${tile.title} အတွက် ဖိုင် အနည်းဆုံး ${tile.minFiles} ခု ရွေးပါ (ယခု ${uris.size} ခု)"
            else "အရင်ဆုံး ဖိုင်ရွေးပါ — ${tile.hint}"
            openConverterPicker(tile.picker)
            return
        }
        val items = uris.zip(selectedNames(tile).ifEmpty { uris.map { converterDisplayName(context, it) } })
        val tier = qualityTier
        val maxDim = maxImageDimension
        val rotation = rotationDegrees
        val flip = flipHorizontal
        when (tile.id) {
            "v1080", "v720", "v480", "vorig", "vsmall", "t_compress" -> {
                val cap = when (tile.id) {
                    "v1080" -> 1080; "v720" -> 720; "vorig" -> 100_000; else -> 480
                }
                val small = tile.id == "vsmall" || tile.id == "t_compress"
                val videoBitrate = videoBitrateFor(cap, small, tier)
                val audioBitrate = audioBitrateFor(128, tier)
                runConvertQueue(items, tile.title) { uri, onProgress ->
                    convertMediaSuspend(context, uri, "video", cap, onProgress,
                        { activeMediaCancel = it }, { activeTransformer = it },
                        videoBitrate = videoBitrate, audioBitrate = audioBitrate)
                }
            }
            "vextract", "a_extract", "t_extract" -> {
                val audioBitrate = audioBitrateFor(128, tier)
                runConvertQueue(items, "M4A") { uri, onProgress ->
                    convertMediaSuspend(context, uri, "audio", 1080, onProgress,
                        { activeMediaCancel = it }, { activeTransformer = it },
                        audioBitrate = audioBitrate)
                }
            }
            "a_m4a", "a_m4a_high", "a_m4a_small" -> {
                val baseKbps = when (tile.id) { "a_m4a_high" -> 192; "a_m4a_small" -> 64; else -> 128 }
                val audioBitrate = audioBitrateFor(baseKbps, tier)
                runConvertQueue(items, tile.title) { uri, onProgress ->
                    convertMediaSuspend(context, uri, "audio", 1080, onProgress,
                        { activeMediaCancel = it }, { activeTransformer = it },
                        audioBitrate = audioBitrate)
                }
            }
            "a_wav", "a_wav_extract" -> runConvertQueue(items, "WAV") { uri, _ ->
                withContext(Dispatchers.IO) { convertAudioToWav(context, uri) { queueCancelled } }
            }
            "i_jpg", "i_png", "i_webp", "i_jpg_small" -> {
                val format = when (tile.id) { "i_png" -> "PNG"; "i_webp" -> "WEBP"; else -> "JPEG" }
                val small = tile.id == "i_jpg_small"
                val quality = imageQualityFor(tier, small)
                val dim = if (small) minOf(maxDim, 1200) else maxDim
                runConvertQueue(items, tile.title) { uri, _ ->
                    withContext(Dispatchers.IO) {
                        convertImageFile(context, uri, format, quality, dim, rotation, flip) { queueCancelled }
                    }
                }
            }
            "t_resize" -> {
                val dim = when (tier) { "Low" -> 1200; "High" -> 2048; else -> 1600 }
                val quality = imageQualityFor(tier, small = false)
                runConvertQueue(items, "JPG ${dim}px") { uri, _ ->
                    withContext(Dispatchers.IO) {
                        convertImageFile(context, uri, "JPEG", quality, dim, 0, false) { queueCancelled }
                    }
                }
            }
            "t_rotate" -> {
                val angle = if (rotation != 0) rotation else 90
                val quality = imageQualityFor(tier, small = false)
                runConvertQueue(items, "JPG ${angle}°") { uri, _ ->
                    withContext(Dispatchers.IO) {
                        convertImageFile(context, uri, "JPEG", quality, maxDim, angle, flip) { queueCancelled }
                    }
                }
            }
            "i_pdf", "d_image_pdf" -> runConvertQueue(items, "PDF") { uri, _ ->
                withContext(Dispatchers.IO) { convertImageToPdfFile(context, uri, maxDim) { queueCancelled } }
            }
            "i_images_pdf", "d_images_pdf" -> runConversion("Images to PDF") { isCancelled ->
                combineImagesToPdf(context, uris, maxDim, isCancelled)
            }
            "d_merge", "t_merge" -> {
                val scale = docsRenderScale(tier, 1.5f)
                runConversion("Merge PDFs") { isCancelled -> mergePdfDocuments(context, uris, scale, isCancelled) }
            }
            "d_zip", "t_split" -> {
                val scale = docsRenderScale(tier, 2f)
                runConvertQueue(items, "Pages ZIP") { uri, _ ->
                    withContext(Dispatchers.IO) { exportPdfPagesZipFile(context, uri, scale) { queueCancelled } }
                }
            }
            "d_first" -> {
                val scale = docsRenderScale(tier, 2f)
                runConvertQueue(items, "First Page PNG") { uri, _ ->
                    withContext(Dispatchers.IO) { exportPdfFirstPageFile(context, uri, scale) { queueCancelled } }
                }
            }
            "d_range" -> {
                if (pdfPageRange.isBlank()) {
                    status = "Page range အရင် သတ်မှတ်ပါ (ဥပမာ 1-3, 5)"
                    showSettings = true
                } else {
                    val range = pdfPageRange
                    val scale = docsRenderScale(tier, 2f)
                    runConvertQueue(items, "PDF pages $range") { uri, _ ->
                        withContext(Dispatchers.IO) { exportPdfPageRange(context, uri, range, scale) { queueCancelled } }
                    }
                }
            }
        }
    }

    fun resetAll() {
        if (working) return
        clearSelection("videos"); clearSelection("audios")
        clearSelection("images"); clearSelection("pdfs")
        convertJobs = emptyList()
        mediaProgress = 0f
        status = "Ready • အဆင်သင့်ဖြစ်ပါပြီ — ဖိုင်ရွေးပြီး Convert နှိပ်ပါ"
    }

    // --- Dialogs (queue / settings / exports / picker) ---
    if (converterPickerOpen) {
        AlertDialog(
            onDismissRequest = { converterPickerOpen = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = CcTextPrimary,
            textContentColor = CcTextPrimary,
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("ဖိုင်ရွေးပါ • Choose files", fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(converterPickerFolder?.name ?: "Phone Storage", fontSize = 11.sp,
                        color = CcTextSecondary, maxLines = 1)
                }
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = converterPickerFolder?.uri != converterPickerRoot?.uri,
                            onClick = { converterPickerFolder = converterPickerFolder?.parentFile }) {
                            Text("↑ Up", color = if (converterPickerFolder?.uri != converterPickerRoot?.uri) accentText else CcTextMuted)
                        }
                        Spacer(Modifier.weight(1f))
                        Text("${converterPickerSelected.size} selected", fontSize = 11.sp, color = CcTextSecondary)
                    }
                    HorizontalDivider(color = CcBorder)
                    if (converterPickerLoading) {
                        Column(
                            Modifier.fillMaxWidth().height(180.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            CircularProgressIndicator(color = style.accent)
                            Spacer(Modifier.height(10.dp))
                            Text("Loading files…", color = CcTextSecondary, fontSize = 12.sp)
                        }
                    } else if (converterPickerItems.isEmpty()) {
                        Box(Modifier.fillMaxWidth().height(150.dp), contentAlignment = Alignment.Center) {
                            Text("No matching files or folders here.\nဤနေရာတွင် ကိုက်ညီသောဖိုင် မရှိပါ။", color = CcTextSecondary, fontSize = 13.sp, textAlign = TextAlign.Center)
                        }
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 330.dp)) {
                            items(converterPickerItems, key = { it.uri.toString() }) { doc ->
                                val uri = doc.uri.toString()
                                val selected = uri in converterPickerSelected
                                Row(
                                    Modifier.fillMaxWidth().clickable {
                                        if (doc.isDirectory) converterPickerFolder = doc
                                        else converterPickerSelected =
                                            if (selected) converterPickerSelected - uri
                                            else converterPickerSelected + (uri to doc.uri)
                                    }.padding(vertical = 9.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(if (doc.isDirectory) Icons.Default.Folder else when (converterPickerCategory) {
                                        "images" -> Icons.Default.Image
                                        "pdfs" -> Icons.Default.PictureAsPdf
                                        "audios" -> Icons.Default.AudioFile
                                        else -> Icons.Default.Movie
                                    }, null, tint = accentText)
                                    Spacer(Modifier.width(10.dp))
                                    Text(doc.name ?: "Unnamed", modifier = Modifier.weight(1f),
                                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                                        color = CcTextPrimary, fontSize = 13.sp)
                                    if (doc.isDirectory) Icon(Icons.Default.ChevronRight, null, tint = CcTextMuted)
                                    else Checkbox(
                                        checked = selected,
                                        onCheckedChange = {
                                            converterPickerSelected =
                                                if (it) converterPickerSelected + (uri to doc.uri)
                                                else converterPickerSelected - uri
                                        },
                                        colors = CheckboxDefaults.colors(
                                            checkedColor = style.accent,
                                            uncheckedColor = CcTextMuted,
                                            checkmarkColor = Color.White
                                        )
                                    )
                                }
                                HorizontalDivider(color = CcBorder)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = converterPickerSelected.isNotEmpty(),
                    onClick = { applyConverterPickerSelection(converterPickerSelected.values.toList()) }
                ) { Text("Use selected (${converterPickerSelected.size})", color = if (converterPickerSelected.isNotEmpty()) accentText else CcTextMuted) }
            },
            dismissButton = {
                TextButton(onClick = { converterPickerOpen = false }) {
                    Text("Cancel", color = CcTextSecondary)
                }
            }
        )
    }

    if (showQueue) {
        AlertDialog(
            onDismissRequest = { showQueue = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = CcTextPrimary,
            textContentColor = CcTextPrimary,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Conversion queue • စာရင်း", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text("${convertJobs.count { it.state == "Done" }}/${convertJobs.size} done",
                        fontSize = 11.sp, color = CcTextSecondary)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (convertJobs.isEmpty()) {
                        Text("Queue ထဲတွင် ဖိုင်မရှိသေးပါ။", color = CcTextSecondary, fontSize = 13.sp)
                    } else {
                        LazyColumn(
                            Modifier.fillMaxWidth().heightIn(max = 380.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(convertJobs, key = { it.id }) { job ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        when (job.state) {
                                            "Done" -> Icons.Default.CheckCircle
                                            "Failed" -> Icons.Default.ErrorOutline
                                            "Converting" -> Icons.Default.Sync
                                            "Cancelled" -> Icons.Default.Close
                                            else -> Icons.Default.HourglassEmpty
                                        },
                                        null,
                                        tint = when (job.state) {
                                            "Done" -> Color(0xFF059669)
                                            "Failed" -> MaterialTheme.colorScheme.error
                                            "Cancelled" -> CcTextMuted
                                            else -> accentText
                                        },
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Spacer(Modifier.width(9.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(job.name, fontSize = 12.sp, color = CcTextPrimary,
                                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        Text(
                                            when (job.state) {
                                                "Done" -> "Done → ${job.message}"
                                                "Failed" -> "Failed: ${job.message}"
                                                "Converting" -> "Converting to ${job.target}… ${(job.progress * 100).toInt()}%"
                                                "Cancelled" -> "Cancelled • ${job.message}"
                                                else -> "Waiting • to ${job.target}"
                                            },
                                            fontSize = 11.sp,
                                            color = if (job.state == "Failed") MaterialTheme.colorScheme.error else CcTextSecondary,
                                            maxLines = 2, overflow = TextOverflow.Ellipsis
                                        )
                                        if (job.state == "Converting") {
                                            LinearProgressIndicator(
                                                progress = { job.progress.coerceIn(0f, 1f) },
                                                color = style.accent,
                                                trackColor = CcGlass,
                                                modifier = Modifier.fillMaxWidth().padding(top = 3.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (working && cancellableWorking) {
                        TextButton(onClick = { cancelQueue() }) {
                            Text("Cancel queue • အားလုံးရပ်မည်", color = MaterialTheme.colorScheme.error)
                        }
                    }
                    if (!working && convertJobs.isNotEmpty()) {
                        TextButton(onClick = { convertJobs = emptyList() }) {
                            Text("Clear queue", color = CcTextSecondary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showQueue = false }) {
                    Text("Close", color = accentText)
                }
            }
        )
    }

    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = CcTextPrimary,
            textContentColor = CcTextPrimary,
            title = { Text("Settings • ဆက်တင်များ", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Text("Image max dimension — longer-side cap for Image tiles and image→PDF (not Resize / JPG Small)", fontSize = 12.sp, color = CcTextSecondary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(3000 to "3000", 2048 to "2048", 1600 to "1600", 1200 to "1200").forEach { (value, label) ->
                            val selected = maxImageDimension == value
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) style.accent.copy(alpha = 0.22f) else CcGlass.copy(alpha = 0.6f))
                                    .border(1.dp, if (selected) style.accent.copy(alpha = 0.7f) else CcBorder, RoundedCornerShape(10.dp))
                                    .clickable(enabled = !working) {
                                        maxImageDimension = value
                                        converterSettings.edit().putInt("max_image_dimension", value).apply()
                                    }
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(label, fontSize = 12.sp,
                                    color = if (selected) accentText else CcTextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                    Text("Rotate image — JPG/PNG/WebP tiles; Rotate tool uses 90° when this is 0°", fontSize = 12.sp, color = CcTextSecondary)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0, 90, 180, 270).forEach { angle ->
                            val selected = rotationDegrees == angle
                            Box(
                                Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                                    .background(if (selected) style.accent.copy(alpha = 0.22f) else CcGlass.copy(alpha = 0.6f))
                                    .border(1.dp, if (selected) style.accent.copy(alpha = 0.7f) else CcBorder, RoundedCornerShape(10.dp))
                                    .clickable(enabled = !working) { rotationDegrees = angle; converterSettings.edit().putInt("rotation_degrees", angle).apply() }
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text("${angle}°", fontSize = 12.sp,
                                    color = if (selected) accentText else CcTextSecondary,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(
                            checked = flipHorizontal,
                            onCheckedChange = { flipHorizontal = it; converterSettings.edit().putBoolean("flip_horizontal", it).apply() },
                            enabled = !working,
                            colors = CheckboxDefaults.colors(
                                checkedColor = style.accent,
                                uncheckedColor = CcTextMuted,
                                checkmarkColor = Color.White
                            )
                        )
                        Text("Flip horizontally • ဘယ်ညာလှန် (same tiles as Rotate)", fontSize = 13.sp, color = CcTextPrimary)
                    }
                    HorizontalDivider(color = CcBorder)
                    Text("PDF page range (Docs → Page Range)", fontSize = 12.sp, color = CcTextSecondary)
                    OutlinedTextField(
                        value = pdfPageRange,
                        onValueChange = { pdfPageRange = it; converterSettings.edit().putString("pdf_page_range", it).apply() },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = true,
                        enabled = !working,
                        label = { Text("Page range") },
                        supportingText = { Text("Example: 1-3, 5, 8-10") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedTextColor = CcTextPrimary,
                            unfocusedTextColor = CcTextPrimary,
                            focusedBorderColor = style.accent,
                            unfocusedBorderColor = CcTextMuted,
                            focusedLabelColor = accentText,
                            unfocusedLabelColor = CcTextSecondary,
                            cursorColor = accentText
                        )
                    )
                    HorizontalDivider(color = CcBorder)
                    Text(
                        "Quality pills scale the tile preset (e.g. M4A High is 192 kbps at Medium, 96 at Low, 256 at High). Lossless/fixed tiles ignore the pills.",
                        fontSize = 11.sp, color = CcTextSecondary
                    )
                    Text(
                        "MP3/OGG/FLAC/MKV/WebM encoding is not built into Android, so those targets are not offered — M4A plays everywhere MP3 does, and MP4 plays everywhere.",
                        fontSize = 11.sp, color = CcTextSecondary
                    )
                    Text(
                        "Merge PDF / Page Range: စာမျက်နှာများ ပုံဖြစ်သွားမည် — pages become images " +
                            "(original page size is kept, but text is no longer selectable/searchable).",
                        fontSize = 11.sp, color = CcTextSecondary
                    )
                    Text(
                        "Original files are never overwritten. Outputs go to Download / Pro File Manager, organized by type in the Exports hub.",
                        fontSize = 11.sp, color = CcTextSecondary
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSettings = false }) {
                    Text("Done", color = accentText)
                }
            }
        )
    }

    if (showExports) {
        AlertDialog(
            onDismissRequest = { showExports = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = CcTextPrimary,
            textContentColor = CcTextPrimary,
            title = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Exports • ထုတ်ထားသောဖိုင်များ", fontSize = 16.sp, fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f))
                    Text("${exports.size} files", fontSize = 11.sp, color = CcTextSecondary)
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Download / Pro File Manager — organized by type in the Exports hub",
                        fontSize = 11.sp, color = CcTextSecondary)
                    if (exports.isEmpty()) {
                        Text("No converted files yet. ပြောင်းထားသောဖိုင် မရှိသေးပါ။",
                            fontSize = 13.sp, color = CcTextSecondary)
                    } else {
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                            items(exports.take(20), key = { it.uri }) { item ->
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(item.name, Modifier.weight(1f), maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 12.sp, color = CcTextPrimary)
                                    IconButton(onClick = { openExport(context, item) }) {
                                        Icon(Icons.Default.PlayCircleFilled, "Open export", tint = accentText)
                                    }
                                    IconButton(onClick = { shareExport(context, item) }) {
                                        Icon(Icons.Default.Share, "Share export", tint = CcTextSecondary)
                                    }
                                    IconButton(onClick = { exportDeleteTarget = item }) {
                                        Icon(Icons.Default.DeleteOutline, "Delete converted file",
                                            tint = MaterialTheme.colorScheme.error)
                                    }
                                }
                                HorizontalDivider(color = CcBorder)
                            }
                        }
                        if (exports.size > 20) {
                            Text("Showing the 20 most recent of ${exports.size}. Older files remain in the Exports hub.",
                                fontSize = 11.sp, color = CcTextSecondary)
                        }
                        TextButton(
                            onClick = {
                                scope.launch {
                                    withContext(Dispatchers.IO) { clearConverterExports(context) }
                                    exports = emptyList()
                                    status = "Export history cleared. The files themselves are kept in the Exports hub."
                                }
                            },
                            modifier = Modifier.align(Alignment.End)
                        ) {
                            Icon(Icons.Default.DeleteOutline, null, tint = CcTextSecondary)
                            Spacer(Modifier.width(4.dp))
                            Text("Clear history", color = CcTextSecondary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showExports = false }) {
                    Text("Close", color = accentText)
                }
            }
        )
    }

    exportDeleteTarget?.let { item ->
        AlertDialog(
            onDismissRequest = { exportDeleteTarget = null },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = CcTextPrimary,
            textContentColor = CcTextPrimary,
            title = { Text("Delete exported file?", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text("\"${item.name}\" will be deleted from storage. This cannot be undone.",
                    fontSize = 13.sp, color = CcTextSecondary, maxLines = 3, overflow = TextOverflow.Ellipsis)
            },
            confirmButton = {
                TextButton(onClick = {
                    exportDeleteTarget = null
                    scope.launch {
                        val deleted = withContext(Dispatchers.IO) {
                            deleteConverterExport(context, item)
                        }
                        exports = withContext(Dispatchers.IO) { loadConverterExports(context) }
                        status = if (deleted) "Deleted ${item.name}."
                            else "Could not delete ${item.name}; check file permissions."
                    }
                }) { Text("Delete", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { exportDeleteTarget = null }) { Text("Cancel", color = CcTextSecondary) }
            }
        )
    }

    // --- Main no-scroll screen ---
    val freeStorageLabel = remember(context, exports.size, working) {
        runCatching {
            val available = StatFs(Environment.getDataDirectory().path).availableBytes
            String.format(java.util.Locale.US, "%.1f GB", available / 1_000_000_000.0)
        }.getOrDefault("— GB")
    }
    val currentUris = selectedUris(selectedTile)
    val currentNames = selectedNames(selectedTile)
    val enoughFiles = currentUris.size >= selectedTile.minFiles
    val finishedJobs = convertJobs.count { it.state == "Done" || it.state == "Failed" || it.state == "Cancelled" }
    val overallProgress = when {
        convertJobs.isEmpty() -> 0f
        working -> ((finishedJobs + mediaProgress) / convertJobs.size).coerceIn(0f, 1f)
        else -> (finishedJobs.toFloat() / convertJobs.size).coerceIn(0f, 1f)
    }
    val statusIsError = status.startsWith("Conversion failed") || status.contains("failed")
    // Single-file size label cached in state (content-resolver query is IO
    // and must not run during composition on the main thread).
    var selectedFileSize by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(currentUris) {
        selectedFileSize = if (currentUris.size == 1) {
            withContext(Dispatchers.IO) { converterFileSize(context, currentUris.first()) }
        } else {
            null
        }
    }

    Box(
        modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.background))
        )
    ) {
        // Ambient accent glow at the top, recoloured per category.
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(150.dp)
                .background(
                    Brush.verticalGradient(
                        listOf(style.accent.copy(alpha = 0.18f), Color.Transparent)
                    )
                )
        )
        BoxWithConstraints(Modifier.fillMaxSize()) {
            // Short (landscape) screens: shrink spacing, drop-zone padding
            // and tile subtitles first; the tile grid keeps the remainder.
            val compactHeight = maxHeight < 540.dp
            Column(
                Modifier.fillMaxSize().padding(
                    horizontal = 14.dp, vertical = if (compactHeight) 6.dp else 10.dp
                ),
                verticalArrangement = Arrangement.spacedBy(if (compactHeight) 6.dp else 10.dp)
            ) {
            // 1. Compact header
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(38.dp).clip(RoundedCornerShape(12.dp))
                        .background(Brush.linearGradient(listOf(style.accent, style.accent2))),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Layers, null, tint = Color.White, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text("Converter Center", color = CcTextPrimary, fontSize = 15.sp,
                        fontWeight = FontWeight.Bold, maxLines = 1)
                    Text("ဖိုင်အမျိုးအစားပြောင်းလဲစနစ် • Format Factory",
                        color = CcTextSecondary, fontSize = 10.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis)
                }
                Row(
                    Modifier.ccGlass(RoundedCornerShape(50), alpha = 0.45f)
                        .padding(horizontal = 9.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF059669)))
                    Spacer(Modifier.width(5.dp))
                    Text("$freeStorageLabel free", color = CcTextPrimary, fontSize = 10.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                }
                Spacer(Modifier.width(8.dp))
                Box(
                    Modifier.size(48.dp).clickable { showSettings = true },
                    contentAlignment = Alignment.Center
                ) {
                    Box(
                        Modifier.size(34.dp).ccGlass(CircleShape, alpha = 0.45f),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(Icons.Default.Settings, "Settings", tint = CcTextSecondary, modifier = Modifier.size(17.dp))
                    }
                }
            }

            // 2. Dashed glass add-file drop zone (multi-select batch)
            val dropShape = RoundedCornerShape(16.dp)
            val dashedBorderMuted = CcTextMuted.copy(alpha = 0.7f)
            Row(
                Modifier.fillMaxWidth()
                    .clip(dropShape)
                    .background(CcGlass.copy(alpha = 0.45f))
                    .drawBehind {
                        drawRoundRect(
                            color = if (currentUris.isEmpty()) dashedBorderMuted
                                else style.accent.copy(alpha = 0.8f),
                            style = Stroke(
                                width = 1.5.dp.toPx(),
                                pathEffect = PathEffect.dashPathEffect(floatArrayOf(14f, 9f))
                            ),
                            cornerRadius = CornerRadius(16.dp.toPx(), 16.dp.toPx())
                        )
                    }
                    .clickable(enabled = !working) { openConverterPicker(selectedTile.picker) }
                    .padding(horizontal = 12.dp, vertical = if (compactHeight) 6.dp else 11.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(42.dp).clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f))
                        .border(1.dp, CcBorder, RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(selectedTile.icon, null, tint = accentText, modifier = Modifier.size(21.dp))
                }
                Spacer(Modifier.width(11.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            if (currentUris.isEmpty()) "ဖိုင်ထည့်ရန် / Select File"
                            else currentNames.firstOrNull() ?: "Selected file",
                            color = CcTextPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (currentUris.isNotEmpty()) {
                            Spacer(Modifier.width(7.dp))
                            Box(
                                Modifier.clip(RoundedCornerShape(7.dp))
                                    .background(style.accent.copy(alpha = 0.18f))
                                    .border(1.dp, style.accent.copy(alpha = 0.35f), RoundedCornerShape(7.dp))
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            ) {
                                Text(
                                    if (currentUris.size == 1) selectedFileSize ?: "…"
                                    else "${currentUris.size} files",
                                    color = accentText, fontSize = 9.5.sp, fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                    Text(
                        if (currentUris.isEmpty()) selectedTile.hint
                        else "${currentUris.size} file(s) • ${selectedTile.title} အတွက် အဆင်သင့်" +
                            if (currentUris.size > 1) " (+${currentUris.size - 1} more)" else "",
                        color = CcTextSecondary, fontSize = 10.sp, maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Spacer(Modifier.width(8.dp))
                if (currentUris.isEmpty()) {
                    Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                        Box(
                            Modifier.size(28.dp).clip(RoundedCornerShape(9.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Add, "Add files", tint = CcTextSecondary, modifier = Modifier.size(16.dp))
                        }
                    }
                } else {
                    Box(
                        Modifier.size(48.dp).clickable(enabled = !working) {
                            clearSelection(selectedTile.picker)
                            status = selectedTile.hint
                        },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier.size(28.dp).clip(RoundedCornerShape(9.dp))
                                .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(Icons.Default.Close, "Clear selected files", tint = CcTextSecondary, modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

            // 3. Category tabs (segmented control)
            Row(
                Modifier.fillMaxWidth().ccGlass(RoundedCornerShape(14.dp), alpha = 0.45f).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                converterCategories.forEach { category ->
                    val selected = selectedCategory == category.name
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                            .background(if (selected) category.accent.copy(alpha = 0.18f) else Color.Transparent)
                            .border(
                                1.dp,
                                if (selected) category.accent.copy(alpha = 0.4f) else Color.Transparent,
                                RoundedCornerShape(10.dp)
                            )
                            .clickable(enabled = !working && !selected) { selectCategory(category.name) }
                            .heightIn(min = 48.dp)
                            .padding(vertical = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Icon(
                            category.icon, null,
                            tint = if (selected) {
                                if (MaterialTheme.colorScheme.background.luminance() < 0.5f) category.accentLight else category.accent
                            } else CcTextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            category.label, fontSize = 10.sp,
                            color = if (selected) {
                                if (MaterialTheme.colorScheme.background.luminance() < 0.5f) category.accentLight else category.accent
                            } else CcTextSecondary,
                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1
                        )
                    }
                }
            }

            // 4. Output format heading + 3x2 tile grid filling remaining height
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(style.accent))
                Spacer(Modifier.width(6.dp))
                Text("Output Format (ပြောင်းလဲမည့်ပုံစံ)", color = CcTextPrimary,
                    fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                // Persisted image options are invisible otherwise: show a
                // chip whenever rotate/flip/max-dimension is non-default.
                if (rotationDegrees != 0 || flipHorizontal || maxImageDimension != 3000) {
                    Box(
                        Modifier.clip(RoundedCornerShape(8.dp))
                            .background(style.accent.copy(alpha = 0.15f))
                            .border(1.dp, style.accent.copy(alpha = 0.45f), RoundedCornerShape(8.dp))
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            listOfNotNull(
                                if (rotationDegrees != 0) "လှည့် ${rotationDegrees}°" else null,
                                if (flipHorizontal) "ဘယ်ညာလှန်" else null,
                                if (maxImageDimension != 3000) "≤${maxImageDimension}px" else null
                            ).joinToString(" • "),
                            color = accentText, fontSize = 9.5.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                    Spacer(Modifier.width(6.dp))
                }
                Box(
                    Modifier.clip(RoundedCornerShape(8.dp))
                        .background(style.accent.copy(alpha = 0.15f))
                        .border(1.dp, style.accent.copy(alpha = 0.3f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 8.dp, vertical = 3.dp)
                ) {
                    Text(selectedTile.title, color = accentText,
                        fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }
            }
            Column(
                Modifier.fillMaxWidth().weight(1f),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                tiles.chunked(3).forEach { rowTiles ->
                    Row(
                        Modifier.fillMaxWidth().weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        rowTiles.forEach { tile ->
                            ConverterFormatTile(
                                tile = tile,
                                selected = tile.id == selectedTile.id,
                                style = style,
                                enabled = !working,
                                modifier = Modifier.weight(1f).fillMaxHeight(),
                                showSubtitle = !compactHeight
                            ) { selectTile(tile) }
                        }
                        repeat(3 - rowTiles.size) { Spacer(Modifier.weight(1f)) }
                    }
                }
            }

            // 5. Quality pills + output folder indicator
            Row(
                Modifier.fillMaxWidth().ccGlass(RoundedCornerShape(14.dp), alpha = 0.45f)
                    .padding(if (compactHeight) 3.dp else 7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.75f)).padding(3.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    listOf("Low", "Medium", "High").forEach { tier ->
                        val selected = qualityTier == tier
                        val pillEnabled = !working && selectedTile.qualityApplies
                        Box(
                            Modifier.clip(RoundedCornerShape(8.dp))
                                .background(
                                    when {
                                        selected && selectedTile.qualityApplies -> style.accent.copy(alpha = 0.85f)
                                        selected -> CcGlass
                                        else -> Color.Transparent
                                    }
                                )
                                .clickable(enabled = pillEnabled) { selectQuality(tier) }
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 11.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                when (tier) {
                                    "Low" -> "နိမ့်"; "High" -> "မြင့်"; else -> "အလယ်"
                                },
                                fontSize = 10.5.sp,
                                color = when {
                                    !selectedTile.qualityApplies -> CcTextMuted
                                    selected -> Color.White
                                    else -> CcTextSecondary
                                },
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium
                            )
                        }
                    }
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    if (selectedTile.qualityApplies) "အရည်အသွေး" else "ပုံသေ",
                    color = CcTextMuted, fontSize = 9.5.sp, maxLines = 1
                )
                Spacer(Modifier.weight(1f))
                Row(
                    Modifier.clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.6f))
                        .border(1.dp, CcBorder, RoundedCornerShape(10.dp))
                        .clickable { showExports = true }
                        .heightIn(min = 48.dp)
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Folder, null, tint = Color(0xFFD97706), modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("ထုတ်ထားပြီး", color = CcTextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Medium)
                    if (exports.isNotEmpty()) {
                        Text(" (${exports.size})", color = CcTextSecondary, fontSize = 10.sp)
                    }
                }
            }

            // 6. Progress strip (tap to open the batch queue)
            Column(
                Modifier.fillMaxWidth().ccGlass(RoundedCornerShape(14.dp), alpha = 0.45f)
                    .clickable(enabled = convertJobs.isNotEmpty()) { showQueue = true }
                    .padding(horizontal = 12.dp, vertical = if (compactHeight) 5.dp else 9.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        Modifier.size(7.dp).clip(CircleShape).background(
                            when {
                                statusIsError -> MaterialTheme.colorScheme.error
                                working -> style.accent
                                status.startsWith("✓") -> Color(0xFF059669)
                                else -> CcTextMuted
                            }
                        )
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        status, color = if (statusIsError) MaterialTheme.colorScheme.error else CcTextPrimary,
                        fontSize = 10.5.sp, fontWeight = FontWeight.Medium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    if (convertJobs.isNotEmpty()) {
                        Text(
                            "Queue $finishedJobs/${convertJobs.size} ›",
                            color = accentText, fontSize = 10.sp, fontWeight = FontWeight.Bold
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        if (working && convertJobs.isEmpty()) "…"
                        else "${(overallProgress * 100).toInt()}%",
                        color = CcTextPrimary, fontSize = 10.5.sp, fontWeight = FontWeight.Bold
                    )
                }
                if (working && convertJobs.isEmpty()) {
                    LinearProgressIndicator(
                        color = style.accent,
                        trackColor = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50))
                    )
                } else Box(
                    Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(50))
                        .background(MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    val fillFraction = overallProgress
                    if (fillFraction > 0f) {
                        Box(
                            Modifier.fillMaxWidth(fillFraction).fillMaxHeight()
                                .clip(RoundedCornerShape(50))
                                .background(Brush.horizontalGradient(listOf(style.accent, style.accent2)))
                        )
                    }
                }
            }

            // 7. Bottom action bar: reset + Convert Now
            Row(
                Modifier.fillMaxWidth().padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(if (compactHeight) 48.dp else 52.dp).ccGlass(RoundedCornerShape(16.dp), alpha = 0.5f)
                        .clickable(enabled = !working) { resetAll() },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Default.Refresh, "Reset", tint = CcTextSecondary, modifier = Modifier.size(21.dp))
                }
                val convertEnabled = !working || cancellableWorking
                Box(
                    Modifier.weight(1f).height(if (compactHeight) 48.dp else 52.dp).clip(RoundedCornerShape(16.dp))
                        .background(
                            Brush.horizontalGradient(
                                if (working && cancellableWorking)
                                    listOf(Color(0xFFDC2626), Color(0xFFF43F5E))
                                else listOf(style.accent, style.accent2)
                            ),
                            alpha = if (!working && !enoughFiles) 0.55f else 1f
                        )
                        .clickable(enabled = convertEnabled) {
                            if (working) cancelQueue() else convertNow()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (working && !cancellableWorking) {
                            CircularProgressIndicator(
                                color = Color.White, strokeWidth = 2.dp,
                                modifier = Modifier.size(17.dp)
                            )
                        } else {
                            Icon(
                                when {
                                    working -> Icons.Default.Close
                                    !enoughFiles -> Icons.Default.Add
                                    else -> Icons.Default.FlashOn
                                },
                                null, tint = Color.White, modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                working && cancellableWorking -> "Cancel (ရပ်မည်)"
                                working -> "Converting… (ပြောင်းလဲနေသည်)"
                                !enoughFiles -> "ဖိုင်ရွေးပါ • Select Files"
                                else -> "Convert Now (ပြောင်းလဲမည်)"
                            },
                            color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold,
                            maxLines = 1
                        )
                    }
                }
            }
            }
        }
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
    "png" -> "image/png"
    "webp" -> "image/webp"
    "m4a" -> "audio/mp4"
    "wav" -> "audio/wav"
    "mp4" -> "video/mp4"
    else -> "*/*"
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


private fun transformConverterImage(source: Bitmap, rotationDegrees: Int, flipHorizontal: Boolean): Bitmap {
    if (rotationDegrees == 0 && !flipHorizontal) return source
    val matrix = Matrix().apply {
        if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
        if (flipHorizontal) postScale(-1f, 1f)
    }
    return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
}

private fun exportPdfPageRange(
    context: Context, source: Uri, range: String, renderScale: Float = 2f,
    isCancelled: () -> Boolean = { false }
): String {
    val document = PdfDocument()
    return try {
        var exported = 0
        withOpenPdf(context, source) { renderer ->
            val pages = parsePdfPageRange(range, renderer.pageCount)
            pages.forEach { pageNumber ->
                if (isCancelled()) throw IOException("Conversion cancelled.")
                renderer.openPage(pageNumber - 1).use { page ->
                    val cap = 1200f * renderScale
                    val scale = minOf(renderScale, cap / page.width.coerceAtLeast(1), cap / page.height.coerceAtLeast(1))
                    val bitmap = Bitmap.createBitmap((page.width * scale).toInt().coerceAtLeast(1), (page.height * scale).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                    try {
                        Canvas(bitmap).drawColor(android.graphics.Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        // Original page size in points; bitmap scaled
                        // into it (pages become images — disclosed in UI).
                        val outputPage = document.startPage(
                            PdfDocument.PageInfo.Builder(page.width, page.height, exported + 1).create()
                        )
                        outputPage.canvas.drawBitmap(
                            bitmap, null,
                            android.graphics.RectF(0f, 0f, page.width.toFloat(), page.height.toFloat()),
                            android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                        )
                        document.finishPage(outputPage)
                        exported++
                    } finally { bitmap.recycle() }
                }
            }
        }
        if (isCancelled()) throw IOException("Conversion cancelled.")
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
    val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
        ?: throw IOException("Unsupported image format")
    // Bake EXIF orientation into the pixels so converted/PDF output is not
    // sideways; any user rotation is applied afterwards by the caller.
    val orientation = runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            android.media.ExifInterface(stream).getAttributeInt(
                android.media.ExifInterface.TAG_ORIENTATION,
                android.media.ExifInterface.ORIENTATION_NORMAL
            )
        }
    }.getOrNull() ?: android.media.ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix()
    when (orientation) {
        android.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
        android.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
        android.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
        android.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
        android.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
        android.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
            matrix.postRotate(90f); matrix.postScale(-1f, 1f)
        }
        android.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
            matrix.postRotate(270f); matrix.postScale(-1f, 1f)
        }
        else -> return exactCapBitmap(decoded, maxDimension, boundsExceedCap(bounds, maxDimension))
    }
    val oriented = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
    if (oriented !== decoded) decoded.recycle()
    return exactCapBitmap(oriented, maxDimension, boundsExceedCap(bounds, maxDimension))
}

/**
 * Scale [source] so its longer side is exactly [maxDimension] when it
 * exceeds the cap. Sampled decoding alone only lands near the cap
 * (power-of-two steps), so Resize / JPG Small / max-dimension outputs
 * were undersized; this final createScaledBitmap makes the cap exact.
 * Images already within the cap are returned untouched; an over-cap
 * original whose sampled decode undershot the cap is scaled up to it
 * (at most the sampling step), so the output dimension is exact.
 */
private fun boundsExceedCap(bounds: BitmapFactory.Options, maxDimension: Int): Boolean =
    maxOf(bounds.outWidth, bounds.outHeight) > maxDimension

private fun exactCapBitmap(source: Bitmap, maxDimension: Int, originalExceedsCap: Boolean): Bitmap {
    val longer = maxOf(source.width, source.height)
    // Within-cap originals keep their size; over-cap originals land on
    // the exact cap even when power-of-two sampling undershot it.
    if (maxDimension <= 0 || !originalExceedsCap || longer == maxDimension) return source
    val scale = maxDimension.toFloat() / longer.toFloat()
    val targetWidth = (source.width * scale).toInt().coerceAtLeast(1)
    val targetHeight = (source.height * scale).toInt().coerceAtLeast(1)
    // Rounding must not push the longer side off the exact cap.
    val exactWidth = if (source.width >= source.height) maxDimension else targetWidth
    val exactHeight = if (source.height > source.width) maxDimension else targetHeight
    val scaled = Bitmap.createScaledBitmap(source, exactWidth, exactHeight, true)
    if (scaled !== source) source.recycle()
    return scaled
}

private fun withOpenPdf(context: Context, uri: Uri, block: (PdfRenderer) -> Unit) {
    val descriptor: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: throw IOException("Cannot open PDF")
    descriptor.use { pfd -> PdfRenderer(pfd).use(block) }
}

private fun renderPdfPage(context: Context, uri: Uri, index: Int, renderScale: Float = 2f): Bitmap {
    var result: Bitmap? = null
    withOpenPdf(context, uri) { renderer ->
        if (index !in 0 until renderer.pageCount) throw IOException("PDF page does not exist")
        renderer.openPage(index).use { page ->
            val cap = 1500f * renderScale
            val scale = minOf(renderScale, cap / page.width.coerceAtLeast(1), cap / page.height.coerceAtLeast(1))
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
@androidx.annotation.OptIn(UnstableApi::class)
private suspend fun convertMediaSuspend(
    context: Context,
    source: Uri,
    mode: String,
    resolutionCap: Int,
    onProgress: (Float) -> Unit,
    registerCancel: ((() -> Unit)?) -> Unit,
    registerTransformer: (Transformer?) -> Unit,
    videoBitrate: Int = 0,
    audioBitrate: Int = 0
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
                // Cap the SHORT side: 1920x1080 is "1080p" and stays as-is
                // at a 1080 cap; at 720 it scales to 1280x720.
                val shortSide = minOf(width, height)
                if (shortSide > 0 && shortSide > resolutionCap) scale = resolutionCap.toFloat() / shortSide.toFloat()
            } finally { retriever.release() }
            if (scale < 1f) {
                val effect = ScaleAndRotateTransformation.Builder().setScale(scale, scale).build()
                editedBuilder.setEffects(Effects(emptyList(), listOf(effect)))
            }
        }
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val finished = java.util.concurrent.atomic.AtomicBoolean(false)
        val transformerRef = java.util.concurrent.atomic.AtomicReference<Transformer?>(null)
        coroutineScope {
            // Progress polling confined to the main thread: Transformer
            // requires main-thread access and onProgress mutates Compose
            // state. Cancelled as soon as the export finishes.
            val poller = launch(Dispatchers.Main) {
                val holder = androidx.media3.transformer.ProgressHolder()
                while (!finished.get()) {
                    delay(400)
                    val active = transformerRef.get() ?: continue
                    if (finished.get()) break
                    if (runCatching { active.getProgress(holder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED) ==
                        Transformer.PROGRESS_STATE_AVAILABLE
                    ) {
                        onProgress(holder.progress.coerceIn(0, 100) / 100f)
                    }
                }
            }
            try {
                suspendCancellableCoroutine<Unit> { continuation ->
                    // Resume exactly once, whoever wins: completion, error,
                    // or user cancel. Transformer.cancel() does not reliably
                    // deliver onError, so cancel must resume here itself or
                    // the queue hangs forever.
                    fun finishOnce(failure: IOException?) {
                        if (finished.compareAndSet(false, true)) {
                            registerCancel(null); registerTransformer(null)
                            if (continuation.isActive) {
                                if (failure != null) {
                                    continuation.resumeWith(Result.failure(failure))
                                } else {
                                    continuation.resume(Unit)
                                }
                            }
                        }
                    }
                    val listener = object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            finishOnce(
                                if (cancelled.get()) IOException("Conversion cancelled.") else null
                            )
                        }
                        override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                            finishOnce(
                                IOException(if (cancelled.get()) "Conversion cancelled."
                                else "This file could not be converted on this device. It may use an unsupported format.")
                            )
                        }
                    }
                    val builder = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC).addListener(listener)
                    if (!audioOnly) builder.setVideoMimeType(MimeTypes.VIDEO_H264)
                    if (videoBitrate > 0 || audioBitrate > 0) {
                        // Requested bitrates from the quality pills / tile preset.
                        // DefaultEncoderFactory falls back if a device encoder
                        // cannot honour them, so this never blocks a conversion.
                        builder.setEncoderFactory(
                            DefaultEncoderFactory.Builder(context).apply {
                                if (videoBitrate > 0) setRequestedVideoEncoderSettings(
                                    VideoEncoderSettings.Builder().setBitrate(videoBitrate).build()
                                )
                                if (audioBitrate > 0) setRequestedAudioEncoderSettings(
                                    AudioEncoderSettings.Builder().setBitrate(audioBitrate).build()
                                )
                            }.build()
                        )
                    }
                    val transformer = builder.build()
                    transformerRef.set(transformer)
                    registerTransformer(transformer)
                    registerCancel {
                        if (cancelled.compareAndSet(false, true)) {
                            runCatching { transformer.cancel() }
                            finishOnce(IOException("Conversion cancelled."))
                        }
                    }
                    continuation.invokeOnCancellation {
                        cancelled.set(true)
                        runCatching { transformer.cancel() }
                        // Continuation is already cancelled; just stop the
                        // poller and unregister (finishOnce would no-op on
                        // resume, but finished must be set).
                        finished.set(true)
                        registerCancel(null); registerTransformer(null)
                    }
                    transformer.start(editedBuilder.build(), temp.absolutePath)
                }
            } finally {
                finished.set(true)
                poller.cancel()
            }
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
private fun convertAudioToWav(
    context: Context,
    source: Uri,
    isCancelled: () -> Boolean = { false }
): String {
    val extractor = MediaExtractor()
    var codec: MediaCodec? = null
    // Stream decoded PCM to a temp file: holding it in a
    // ByteArrayOutputStream (plus toByteArray copy) OOMs on long files.
    val pcmFile = File(context.cacheDir, "wav_pcm_" + System.currentTimeMillis() + ".pcm")
    var pcmOut: FileOutputStream? = null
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

        val pcmStream = FileOutputStream(pcmFile)
        pcmOut = pcmStream
        val pcmChannel = pcmStream.channel
        var pcmSize = 0L
        val bufferInfo = MediaCodec.BufferInfo()
        var inputDone = false
        var outputDone = false
        var sampleRate = inputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        var channels = inputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        while (!outputDone) {
            if (isCancelled()) throw IOException("Conversion cancelled.")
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
                    // WAV header below declares 16-bit PCM; refuse anything
                    // else instead of writing a corrupt/mislabelled file.
                    if (format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        format.getInteger(MediaFormat.KEY_PCM_ENCODING) !=
                            android.media.AudioFormat.ENCODING_PCM_16BIT
                    ) {
                        throw IOException(
                            "This file could not be converted on this device. " +
                                "It may use an unsupported format."
                        )
                    }
                }
                outputIndex >= 0 -> {
                    val outputBuffer = codec.getOutputBuffer(outputIndex)
                    if (outputBuffer != null && bufferInfo.size > 0) {
                        outputBuffer.position(bufferInfo.offset)
                        outputBuffer.limit(bufferInfo.offset + bufferInfo.size)
                        while (outputBuffer.hasRemaining()) {
                            pcmSize += pcmChannel.write(outputBuffer)
                        }
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }
        }
        pcmStream.flush()
        pcmStream.close()
        pcmOut = null
        if (pcmSize == 0L) throw IOException("This audio file could not be decoded on this device.")
        if (pcmSize > Int.MAX_VALUE - 36L) throw IOException("This file is too large to convert to WAV.")
        val sourceName = converterDisplayName(context, source)
        val outputName = sourceName.substringBeforeLast('.', sourceName) +
            "_converted_" + System.currentTimeMillis() + ".wav"
        saveToConverterFolder(context, outputName, "audio/wav") { output ->
            writeWavHeader(output, pcmSize.toInt(), sampleRate, channels)
            pcmFile.inputStream().use { it.copyTo(output) }
        }
        return outputName
    } finally {
        runCatching { pcmOut?.close() }
        pcmFile.delete()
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
