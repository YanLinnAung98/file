package com.profilemanager

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Android
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderZip
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.SdCard
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.TextSnippet
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Professional Compose-drawn file/folder icons for the browser.
 *
 * Folders are layered (back panel + tab, paper sheet, gradient front panel,
 * top highlight, soft ground shadow) in the same visual language as the
 * Exports hub folder, with colour variants per storage/pin state. Files are
 * a rounded document sheet with a folded corner, a category glyph and an
 * extension badge (MP4 / JPG / PDF / ZIP / APK / MP3 / DOC ...).
 *
 * Everything is vector-drawn, so it stays crisp at any [size] and works on
 * both light and dark themes (paper/outline colours come from the theme).
 */

internal enum class ProFolderVariant { Normal, Pinned, Usb, Sd, Exports }

private data class FolderPalette(
    val backTop: Color,
    val backBottom: Color,
    val frontTop: Color,
    val frontBottom: Color,
    val outline: Color,
    val badgeBackground: Color,
    val defaultBadge: ImageVector?
)

private fun folderPalette(variant: ProFolderVariant): FolderPalette = when (variant) {
    ProFolderVariant.Normal -> FolderPalette(
        backTop = Color(0xFF2F6FD0), backBottom = Color(0xFF1D4E9E),
        frontTop = Color(0xFF6FB1F5), frontBottom = Color(0xFF2E7DE0),
        outline = Color(0xFF1D4E9E), badgeBackground = Color(0xFF2475E8),
        defaultBadge = null
    )
    // Pinned: deeper indigo folder so it stands out at the top, amber pin badge.
    ProFolderVariant.Pinned -> FolderPalette(
        backTop = Color(0xFF4F46C8), backBottom = Color(0xFF322A8F),
        frontTop = Color(0xFF8B84F2), frontBottom = Color(0xFF5B50D6),
        outline = Color(0xFF322A8F), badgeBackground = Color(0xFFF59E0B),
        defaultBadge = Icons.Default.PushPin
    )
    // USB / OTG drive: teal.
    ProFolderVariant.Usb -> FolderPalette(
        backTop = Color(0xFF0F766E), backBottom = Color(0xFF0B4F4A),
        frontTop = Color(0xFF2DD4BF), frontBottom = Color(0xFF0D9488),
        outline = Color(0xFF0B4F4A), badgeBackground = Color(0xFF0F766E),
        defaultBadge = Icons.Default.Usb
    )
    // SD card: warm orange.
    ProFolderVariant.Sd -> FolderPalette(
        backTop = Color(0xFFC2570B), backBottom = Color(0xFF8F3E06),
        frontTop = Color(0xFFF6A44A), frontBottom = Color(0xFFE07B1F),
        outline = Color(0xFF8F3E06), badgeBackground = Color(0xFFC2570B),
        defaultBadge = Icons.Default.SdCard
    )
    // Exports hub folder: same blue family as the existing Exports icon,
    // with a download badge so exports read instantly.
    ProFolderVariant.Exports -> FolderPalette(
        backTop = Color(0xFF2F6FD0), backBottom = Color(0xFF1D4E9E),
        frontTop = Color(0xFF6FB1F5), frontBottom = Color(0xFF2E7DE0),
        outline = Color(0xFF1D4E9E), badgeBackground = Color(0xFFF59E0B),
        defaultBadge = Icons.Default.Download
    )
}

/**
 * 3D-style folder. [badge] overrides the variant's default badge glyph
 * (used for special folders such as DCIM / Music / Downloads); a pinned
 * folder always shows the pin badge so its state is never ambiguous.
 */
@Composable
internal fun ProFolderIcon(
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    variant: ProFolderVariant = ProFolderVariant.Normal,
    badge: ImageVector? = null,
    badgeColor: Color? = null
) {
    val palette = folderPalette(variant)
    val effectiveBadge = if (variant == ProFolderVariant.Pinned) Icons.Default.PushPin
        else badge ?: palette.defaultBadge
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            // Soft ground shadow.
            drawOval(
                color = Color.Black.copy(alpha = 0.18f),
                topLeft = Offset(w * 0.08f, h * 0.84f),
                size = Size(w * 0.84f, h * 0.12f)
            )
            // Back panel with tab (darker, for depth).
            val backPath = Path().apply {
                moveTo(w * 0.06f, h * 0.30f)
                lineTo(w * 0.06f, h * 0.22f)
                quadraticBezierTo(w * 0.06f, h * 0.15f, w * 0.13f, h * 0.15f)
                lineTo(w * 0.38f, h * 0.15f)
                lineTo(w * 0.47f, h * 0.24f)
                lineTo(w * 0.87f, h * 0.24f)
                quadraticBezierTo(w * 0.94f, h * 0.24f, w * 0.94f, h * 0.31f)
                lineTo(w * 0.94f, h * 0.80f)
                quadraticBezierTo(w * 0.94f, h * 0.87f, w * 0.87f, h * 0.87f)
                lineTo(w * 0.13f, h * 0.87f)
                quadraticBezierTo(w * 0.06f, h * 0.87f, w * 0.06f, h * 0.80f)
                close()
            }
            drawPath(
                backPath,
                brush = Brush.verticalGradient(
                    colors = listOf(palette.backTop, palette.backBottom),
                    startY = h * 0.15f, endY = h * 0.87f
                )
            )
            // Paper sheet peeking out of the folder.
            drawRoundRect(
                color = Color(0xFFF4F8FF),
                topLeft = Offset(w * 0.16f, h * 0.20f),
                size = Size(w * 0.68f, h * 0.30f),
                cornerRadius = CornerRadius(w * 0.03f, w * 0.03f)
            )
            // Front panel (lighter, slight trapezoid for perspective).
            val frontPath = Path().apply {
                moveTo(w * 0.03f, h * 0.38f)
                quadraticBezierTo(w * 0.03f, h * 0.31f, w * 0.10f, h * 0.31f)
                lineTo(w * 0.90f, h * 0.31f)
                quadraticBezierTo(w * 0.97f, h * 0.31f, w * 0.97f, h * 0.38f)
                lineTo(w * 0.93f, h * 0.83f)
                quadraticBezierTo(w * 0.92f, h * 0.90f, w * 0.85f, h * 0.90f)
                lineTo(w * 0.15f, h * 0.90f)
                quadraticBezierTo(w * 0.08f, h * 0.90f, w * 0.07f, h * 0.83f)
                close()
            }
            drawPath(
                frontPath,
                brush = Brush.verticalGradient(
                    colors = listOf(palette.frontTop, palette.frontBottom),
                    startY = h * 0.31f, endY = h * 0.90f
                )
            )
            // Top highlight edge + outline for definition on light backgrounds.
            drawLine(
                color = Color.White.copy(alpha = 0.55f),
                start = Offset(w * 0.10f, h * 0.335f),
                end = Offset(w * 0.90f, h * 0.335f),
                strokeWidth = h * 0.018f
            )
            drawPath(
                frontPath,
                color = palette.outline.copy(alpha = 0.35f),
                style = Stroke(width = h * 0.012f)
            )
        }
        if (effectiveBadge != null) {
            Surface(
                modifier = Modifier.align(Alignment.BottomEnd).size(size * 0.42f),
                shape = RoundedCornerShape(percent = 32),
                color = badgeColor ?: palette.badgeBackground,
                shadowElevation = 2.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        effectiveBadge,
                        contentDescription = null,
                        tint = if ((badgeColor ?: palette.badgeBackground).luminance() > 0.25f)
                            Color(0xFF172033) else Color.White,
                        modifier = Modifier.size(size * 0.26f)
                    )
                }
            }
        }
    }
}

private data class FileCategory(val color: Color, val glyph: ImageVector)

private fun fileCategory(extension: String, mimeType: String?): FileCategory {
    val mime = mimeType.orEmpty().lowercase()
    return when {
        extension == "pdf" || mime == "application/pdf" ->
            FileCategory(Color(0xFFD93A3A), Icons.Default.PictureAsPdf)
        mime.startsWith("video/") || extension in setOf("mp4", "mkv", "mov", "avi", "webm", "3gp", "m4v", "ts") ->
            FileCategory(Color(0xFFC2255C), Icons.Default.Movie)
        mime.startsWith("audio/") || extension in setOf("mp3", "wav", "aac", "m4a", "flac", "ogg", "opus", "amr") ->
            FileCategory(Color(0xFF7C3AED), Icons.Default.MusicNote)
        mime.startsWith("image/") || extension in setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "svg") ->
            FileCategory(Color(0xFF047857), Icons.Default.Image)
        extension in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz") || mime.contains("zip") || mime.contains("archive") ->
            FileCategory(Color(0xFFB45309), Icons.Default.FolderZip)
        extension == "apk" || mime == "application/vnd.android.package-archive" ->
            FileCategory(Color(0xFF1F7A3A), Icons.Default.Android)
        extension in setOf("doc", "docx", "odt", "rtf") || mime.contains("word") ->
            FileCategory(Color(0xFF2563EB), Icons.Default.Description)
        extension in setOf("xls", "xlsx", "csv", "ods") || mime.contains("spreadsheet") || mime.contains("excel") ->
            FileCategory(Color(0xFF15803D), Icons.Default.TableChart)
        extension in setOf("ppt", "pptx", "odp") || mime.contains("presentation") || mime.contains("powerpoint") ->
            FileCategory(Color(0xFFC2410C), Icons.Default.Slideshow)
        extension in setOf("html", "htm", "js", "kt", "java", "py", "json", "xml", "css", "cpp", "c", "h", "sh") ->
            FileCategory(Color(0xFF475569), Icons.Default.Code)
        extension in setOf("txt", "md", "log") || mime.startsWith("text/") ->
            FileCategory(Color(0xFF64748B), Icons.Default.TextSnippet)
        else -> FileCategory(Color(0xFF64748B), Icons.Default.InsertDriveFile)
    }
}

/** Short badge label for a file name: MP4, JPG, PDF, ZIP, APK, MP3, DOC... */
private fun extensionBadge(fileName: String): String {
    val raw = fileName.substringAfterLast('.', "").trim().uppercase()
    val normalized = when (raw) {
        "JPEG" -> "JPG"
        "MPEG" -> "MPG"
        "HTML" -> "HTM"
        else -> raw
    }
    return if (normalized.length in 1..4 && normalized.all { it.isLetterOrDigit() }) normalized else "FILE"
}

/**
 * Document-style file icon: rounded sheet with a folded corner, category
 * glyph, and a coloured extension badge along the bottom edge.
 */
@Composable
internal fun ProFileIcon(
    fileName: String,
    mimeType: String? = null,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp
) {
    val extension = fileName.substringAfterLast('.', "").trim().lowercase()
    val category = fileCategory(extension, mimeType)
    val badgeText = extensionBadge(fileName)
    val paperTop = MaterialTheme.colorScheme.surface
    val paperBottom = MaterialTheme.colorScheme.surfaceVariant
    val outline = MaterialTheme.colorScheme.outline
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val w = this.size.width
            val h = this.size.height
            val left = w * 0.16f
            val right = w * 0.84f
            val top = h * 0.05f
            val bottom = h * 0.95f
            val fold = w * 0.22f
            val radius = w * 0.07f
            // Soft ground shadow.
            drawOval(
                color = Color.Black.copy(alpha = 0.16f),
                topLeft = Offset(w * 0.14f, h * 0.90f),
                size = Size(w * 0.72f, h * 0.09f)
            )
            // Document sheet with the top-right corner cut for the fold.
            val sheet = Path().apply {
                moveTo(left + radius, top)
                lineTo(right - fold, top)
                lineTo(right, top + fold)
                lineTo(right, bottom - radius)
                quadraticBezierTo(right, bottom, right - radius, bottom)
                lineTo(left + radius, bottom)
                quadraticBezierTo(left, bottom, left, bottom - radius)
                lineTo(left, top + radius)
                quadraticBezierTo(left, top, left + radius, top)
                close()
            }
            drawPath(
                sheet,
                brush = Brush.verticalGradient(
                    colors = listOf(paperTop, paperBottom),
                    startY = top, endY = bottom
                )
            )
            drawPath(sheet, color = outline.copy(alpha = 0.45f), style = Stroke(width = h * 0.014f))
            // Folded corner flap in the category colour.
            val flap = Path().apply {
                moveTo(right - fold, top)
                lineTo(right - fold, top + fold)
                lineTo(right, top + fold)
                close()
            }
            drawPath(flap, color = category.color.copy(alpha = 0.85f))
            // Faint ruled lines under the glyph, like a real document.
            val lineColor = outline.copy(alpha = 0.35f)
            drawLine(lineColor, Offset(w * 0.30f, h * 0.56f), Offset(w * 0.70f, h * 0.56f), strokeWidth = h * 0.02f)
            drawLine(lineColor, Offset(w * 0.30f, h * 0.64f), Offset(w * 0.62f, h * 0.64f), strokeWidth = h * 0.02f)
        }
        Icon(
            category.glyph,
            contentDescription = null,
            tint = category.color,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(bottom = size * 0.30f)
                .size(size * 0.36f)
        )
        Surface(
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = size * 0.07f),
            shape = RoundedCornerShape(percent = 28),
            color = category.color,
            shadowElevation = 1.dp
        ) {
            Text(
                badgeText,
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.19f).coerceIn(7f, 15f).sp,
                modifier = Modifier.padding(horizontal = size * 0.09f, vertical = size * 0.025f)
            )
        }
    }
}
