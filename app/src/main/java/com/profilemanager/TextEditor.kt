package com.profilemanager

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.io.File
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Professional in-app text/code viewer + editor for File Manager Professional PRO.
 *
 * Self-contained: no dependency on other app files. The integrator only needs:
 *   if (isEditableTextFile(item.name, item.mimeType)) {
 *       TextEditorScreen(uri = item.doc.uri, displayName = item.name,
 *                        onClose = { preview = null },
 *                        fileSize = item.size, mimeType = item.mimeType)
 *   }
 * The screen presents itself as a full-screen dialog (same pattern as
 * MediaCenter), so it can be called from any composition.
 *
 * Safety rules baked in:
 *  - Explicit Save only; the original file is never auto-overwritten.
 *  - Files over [TEXT_EDITOR_MAX_EDIT_BYTES] bytes or [TEXT_EDITOR_MAX_EDIT_CHARS]
 *    characters open as a read-only truncated preview (Save disabled) so a
 *    truncated buffer can never destroy the original.
 *  - Binary content is detected and shown as an info screen, never as garbled text.
 *  - Unsaved edits are kept as a per-file draft in SharedPreferences and offered
 *    for restore on reopen; the draft is cleared on save/discard.
 */

const val TEXT_EDITOR_MAX_EDIT_BYTES: Int = 2_000_000
const val TEXT_EDITOR_MAX_EDIT_CHARS: Int = 200_000

private const val TEXT_EDITOR_DRAFT_PREFS = "text_editor_drafts"
private const val TEXT_EDITOR_SETTINGS_PREFS = "text_editor_settings"
private const val TEXT_EDITOR_HIGHLIGHT_MAX_CHARS = 50_000
private const val TEXT_EDITOR_EXPORT_CATEGORY = "Documents"

private val editableTextExtensions = setOf(
    "txt", "md", "markdown", "log", "json", "xml", "html", "htm", "css",
    "js", "mjs", "ts", "tsx", "jsx", "kt", "kts", "java", "py", "c", "h",
    "cpp", "cc", "cxx", "hpp", "cs", "sh", "bash", "zsh", "ini", "cfg",
    "conf", "csv", "tsv", "srt", "vtt", "yaml", "yml", "toml", "properties",
    "gradle", "gitignore", "env", "sql", "php", "rb", "go", "rs", "swift",
    "dart", "lua", "pl", "r", "text", "license", "readme"
)

private val editableTextMimeTypes = setOf(
    "application/json", "application/xml", "application/javascript",
    "application/x-javascript", "application/ecmascript", "application/x-sh",
    "application/x-shellscript", "application/yaml", "application/x-yaml",
    "application/toml", "application/x-toml", "application/csv"
)

private val editableTextFileNames = setOf(
    "dockerfile", "makefile", ".gitignore", ".gitattributes", ".env",
    "license", "readme", "changelog", "authors", "notice"
)

/**
 * True when [name]/[mime] should open in the text editor.
 * Extension wins over MIME (so a TypeScript ".ts" file edits as text even if a
 * provider reports it as video/mp2t). Known binary extensions never match.
 */
fun isEditableTextFile(name: String, mime: String?): Boolean {
    val cleanName = name.substringAfterLast('/').trim()
    val ext = cleanName.substringAfterLast('.', "").lowercase()
    if (ext in editableTextExtensions) return true
    if (cleanName.lowercase() in editableTextFileNames) return true
    val cleanMime = mime?.substringBefore(';')?.trim()?.lowercase() ?: return false
    if (cleanMime.startsWith("text/")) return true
    return cleanMime in editableTextMimeTypes
}

/**
 * Heuristic binary check over the whole loaded buffer (not just a sample,
 * so binary data after a long text/BOM prefix is still caught).
 * UTF-16 text (with BOM) is text, not binary, even though it contains NULs;
 * its code units are scanned instead of raw bytes. UTF-32 (either BOM) is
 * unsupported and reported as binary so it opens read-only info, never as
 * garbled editable text. A BOM alone never whitelists the rest of the file.
 */
fun isBinarySample(bytes: ByteArray): Boolean {
    if (bytes.isEmpty()) return false
    fun byteAt(i: Int) = bytes[i].toInt() and 0xFF
    // UTF-32 BOMs first: UTF-32LE (FF FE 00 00) also starts with the
    // UTF-16LE BOM, so it must be checked before UTF-16.
    if (bytes.size >= 4 &&
        ((byteAt(0) == 0xFF && byteAt(1) == 0xFE && byteAt(2) == 0x00 && byteAt(3) == 0x00) ||
            (byteAt(0) == 0x00 && byteAt(1) == 0x00 && byteAt(2) == 0xFE && byteAt(3) == 0xFF))
    ) return true
    // UTF-16 with BOM: scan code units; NUL/control density in decoded
    // units decides, accounting for the expected NUL byte pattern.
    if (bytes.size >= 2 &&
        ((byteAt(0) == 0xFF && byteAt(1) == 0xFE) || (byteAt(0) == 0xFE && byteAt(1) == 0xFF))
    ) {
        val littleEndian = byteAt(0) == 0xFF
        var units = 0
        var controlCount = 0
        var i = 2
        while (i + 1 < bytes.size) {
            val unit = if (littleEndian) byteAt(i) or (byteAt(i + 1) shl 8)
                else (byteAt(i) shl 8) or byteAt(i + 1)
            if (unit == 0) return true
            // Allow tab, LF, FF, CR and ESC (ANSI coloured logs).
            if ((unit < 0x20 && unit != 0x09 && unit != 0x0A && unit != 0x0C &&
                    unit != 0x0D && unit != 0x1B) || unit == 0x7F
            ) controlCount++
            units++
            i += 2
        }
        return units > 0 && controlCount * 100 / units > 30
    }
    // UTF-8 BOM: skip it, but still scan everything after it.
    var start = 0
    if (bytes.size >= 3 && byteAt(0) == 0xEF && byteAt(1) == 0xBB && byteAt(2) == 0xBF) {
        start = 3
    }
    var controlCount = 0
    for (i in start until bytes.size) {
        val b = byteAt(i)
        if (b == 0) return true
        if ((b < 0x20 && b != 0x09 && b != 0x0A && b != 0x0C && b != 0x0D &&
                b != 0x1B) || b == 0x7F
        ) controlCount++
    }
    val scanned = bytes.size - start
    return scanned > 0 && controlCount * 100 / scanned > 30
}

/** MIME type used when saving a copy of [name]; text/plain is the safe default. */
fun textMimeTypeForName(name: String): String {
    return when (name.substringAfterLast('.', "").lowercase()) {
        "md", "markdown" -> "text/markdown"
        "json" -> "application/json"
        "xml" -> "application/xml"
        "html", "htm" -> "text/html"
        "css" -> "text/css"
        "js", "mjs" -> "text/javascript"
        "csv" -> "text/csv"
        "tsv" -> "text/tab-separated-values"
        "yaml", "yml" -> "application/yaml"
        "srt" -> "application/x-subrip"
        "vtt" -> "text/vtt"
        else -> "text/plain"
    }
}

/**
 * Validates a name typed in [CreateTextFileDialog].
 * Returns a bilingual error message, or null when the name is acceptable.
 * A missing extension is acceptable (the dialog appends the chosen one);
 * a non-text extension is rejected so a text file is never disguised.
 */
fun textFileNameError(rawName: String): String? {
    val name = rawName.trim()
    if (name.isEmpty()) return "Enter a file name. • ဖိုင်အမည် ရိုက်ထည့်ပါ။"
    if (name.length > 120) return "Name is too long (max 120 characters). • အမည် ရှည်လွန်းသည်။"
    // Known text dotfiles are legitimate names (.env, .gitignore, ...).
    val lowerName = name.lowercase()
    val isAllowedDotfile = lowerName in setOf(".env", ".gitignore", ".gitattributes") ||
        Regex("^\\.env(\\.[a-z0-9_-]+)?$").matches(lowerName)
    if (name.startsWith(".") && !isAllowedDotfile) {
        return "Only .env / .gitignore style dotfiles can start with a dot. • " +
            ".env / .gitignore ကဲ့သို့ အမည်များသာ အစက်ဖြင့် စနိုင်သည်။"
    }
    if (name.endsWith(".") || name.endsWith(" ")) {
        return "Name must not end with a dot or space. • အမည်အဆုံးတွင် အစက်/နေရာ မထားရပါ။"
    }
    val forbidden = charArrayOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
    if (name.any { it in forbidden || it.isISOControl() }) {
        return "Name cannot contain / \\ : * ? \" < > | • ထိုသင်္ကေတများ သုံး၍မရပါ။"
    }
    val base = name.substringBeforeLast('.', name).uppercase()
    if (base in setOf("CON", "PRN", "AUX", "NUL", "COM1", "LPT1")) {
        return "That name is reserved. • ထိုအမည်ကို သုံး၍မရပါ။"
    }
    val ext = name.substringAfterLast('.', "").lowercase()
    if (!isAllowedDotfile && ext.isNotEmpty() && ext != name.lowercase() &&
        ext !in editableTextExtensions
    ) {
        return "Only text file types can be created here (.$ext is not one). • စာသားဖိုင်အမျိုးအစားသာ ဖန်တီးနိုင်သည်။"
    }
    return null
}

// ---------------------------------------------------------------------------
// Loading / saving
// ---------------------------------------------------------------------------

private data class TextLoadResult(
    val text: String,
    val truncated: Boolean,
    val encodingLabel: String,
    val charsetName: String,
    val hadBom: Boolean,
    val hadCrlf: Boolean,
    val decodeWarning: Boolean,
    val sizeBytes: Long,
    val mime: String?
)

private sealed interface TextLoadOutcome {
    data class Success(val result: TextLoadResult) : TextLoadOutcome
    data class Binary(val sizeBytes: Long, val mime: String?) : TextLoadOutcome
    data class Failure(val message: String) : TextLoadOutcome
}

private fun queryTextFileInfo(context: Context, uri: Uri): Pair<Long, String?> {
    var size = -1L
    runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) size = cursor.getLong(0)
        }
    }
    val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
    return size to mime
}

private suspend fun loadTextFile(
    context: Context,
    uri: Uri,
    knownSizeHint: Long = -1L
): TextLoadOutcome =
    withContext(Dispatchers.IO) {
        val (queriedSize, mime) = queryTextFileInfo(context, uri)
        val knownSize = maxOf(queriedSize, knownSizeHint)
        try {
            val input = context.contentResolver.openInputStream(uri)
                ?: return@withContext TextLoadOutcome.Failure(
                    "Cannot open this file. It may have been moved or deleted.\n" +
                        "ဖိုင်ကို ဖွင့်၍မရပါ။ ရွှေ့ထားခြင်း/ဖျက်ထားခြင်း ဖြစ်နိုင်သည်။"
                )
            // Read at most one byte past the edit limit: enough to know the
            // file is too large, never enough to run out of memory.
            val cap = TEXT_EDITOR_MAX_EDIT_BYTES + 1
            val buffer = ByteArray(cap)
            var total = 0
            input.use { stream ->
                while (total < cap) {
                    val read = stream.read(buffer, total, cap - total)
                    // read == 0 would spin forever on some providers.
                    if (read <= 0) break
                    total += read
                }
            }
            val bytesTruncated = total > TEXT_EDITOR_MAX_EDIT_BYTES ||
                knownSize > TEXT_EDITOR_MAX_EDIT_BYTES
            val bytes = buffer.copyOf(minOf(total, TEXT_EDITOR_MAX_EDIT_BYTES))
            val sizeBytes = if (knownSize >= 0) knownSize else total.toLong()

            if (isBinarySample(bytes)) {
                return@withContext TextLoadOutcome.Binary(sizeBytes, mime)
            }

            // Encoding detection from BOM; default UTF-8 (Burmese-safe).
            var charset: Charset = StandardCharsets.UTF_8
            var charsetName = "UTF-8"
            var encodingLabel = "UTF-8"
            var hadBom = false
            var offset = 0
            if (bytes.size >= 3 &&
                (bytes[0].toInt() and 0xFF) == 0xEF &&
                (bytes[1].toInt() and 0xFF) == 0xBB &&
                (bytes[2].toInt() and 0xFF) == 0xBF
            ) {
                hadBom = true; offset = 3; encodingLabel = "UTF-8 BOM"
            } else if (bytes.size >= 2 &&
                (bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0xFE
            ) {
                charset = Charset.forName("UTF-16LE"); charsetName = "UTF-16LE"
                encodingLabel = "UTF-16LE"; hadBom = true; offset = 2
            } else if (bytes.size >= 2 &&
                (bytes[0].toInt() and 0xFF) == 0xFE && (bytes[1].toInt() and 0xFF) == 0xFF
            ) {
                charset = Charset.forName("UTF-16BE"); charsetName = "UTF-16BE"
                encodingLabel = "UTF-16BE"; hadBom = true; offset = 2
            }

            var decoded = String(bytes, offset, bytes.size - offset, charset)
            // A truncated read can split a multi-byte character at the end.
            if (bytesTruncated) decoded = decoded.trimEnd('\uFFFD')
            val decodeWarning = decoded.contains('\uFFFD')

            // Restore CRLF on save only when the file is uniformly CRLF:
            // at least one CRLF, every LF preceded by CR, every CR
            // followed by LF. Mixed endings are preserved as LF instead
            // of being silently normalised to CRLF.
            var crlfCount = 0
            var uniformCrlf = true
            for (i in decoded.indices) {
                when (decoded[i]) {
                    '\n' -> if (i > 0 && decoded[i - 1] == '\r') crlfCount++
                        else uniformCrlf = false
                    '\r' -> if (i + 1 >= decoded.length || decoded[i + 1] != '\n') {
                        uniformCrlf = false
                    }
                }
            }
            val hadCrlf = uniformCrlf && crlfCount > 0
            // The editor works with LF; CRLF is restored on save.
            var text = decoded.replace("\r\n", "\n").replace('\r', '\n')
            var truncated = bytesTruncated
            if (text.length > TEXT_EDITOR_MAX_EDIT_CHARS) {
                text = text.substring(0, TEXT_EDITOR_MAX_EDIT_CHARS)
                truncated = true
            }
            TextLoadOutcome.Success(
                TextLoadResult(
                    text = text,
                    truncated = truncated,
                    encodingLabel = encodingLabel,
                    charsetName = charsetName,
                    hadBom = hadBom,
                    hadCrlf = hadCrlf,
                    decodeWarning = decodeWarning,
                    sizeBytes = sizeBytes,
                    mime = mime
                )
            )
        } catch (failure: SecurityException) {
            TextLoadOutcome.Failure(
                "Permission denied. The app no longer has access to this file.\n" +
                    "ခွင့်ပြုချက် မရှိတော့ပါ။ ဖိုင်ကို ပြန်ရွေးချယ်ပါ။"
            )
        } catch (failure: Exception) {
            TextLoadOutcome.Failure(
                "Cannot read this file: ${failure.message ?: "unknown error"}\nဖိုင်ကို ဖတ်၍မရပါ။"
            )
        }
    }

/** Encodes editor text back to the file's original encoding/line endings. */
private fun encodeEditorText(
    text: String,
    charsetName: String,
    hadBom: Boolean,
    hadCrlf: Boolean
): ByteArray {
    val restored = if (hadCrlf) text.replace("\n", "\r\n") else text
    val body = restored.toByteArray(Charset.forName(charsetName))
    if (!hadBom) return body
    val bom = when (charsetName) {
        "UTF-16LE" -> byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        "UTF-16BE" -> byteArrayOf(0xFE.toByte(), 0xFF.toByte())
        else -> byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
    }
    return bom + body
}

/**
 * Verifies the stored size at [uri] equals [expectedBytes]: provider SIZE
 * column first, otherwise count bytes by re-reading. Throws on mismatch or
 * when the size cannot be verified, so a non-truncating "w" fallback (or a
 * short write) is never reported as a successful save.
 */
private fun verifyWrittenSize(context: Context, uri: Uri, expectedBytes: Int) {
    val (reportedSize, _) = queryTextFileInfo(context, uri)
    val actualSize: Long = if (reportedSize >= 0) {
        reportedSize
    } else {
        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (failure: Exception) {
            throw IllegalStateException(
                "Save could not be verified: ${failure.message ?: "cannot re-read file"}"
            )
        } ?: throw IllegalStateException("Save could not be verified: cannot re-read file.")
        var total = 0L
        input.use { stream ->
            val chunk = ByteArray(8192)
            while (total <= expectedBytes) {
                val read = stream.read(chunk)
                if (read <= 0) break
                total += read
            }
        }
        total
    }
    if (actualSize != expectedBytes.toLong()) {
        throw IllegalStateException(
            "Save verification failed: wrote $expectedBytes bytes but the " +
                "file now holds $actualSize bytes. Your edits are kept as a draft."
        )
    }
}

/**
 * Best-effort one-time backup of the current content of [uri] as a ".bak"
 * sibling, taken before a truncating save-back. Returns true when a new
 * backup was created (an existing .bak is kept — one-time means the first
 * pre-edit original, never overwritten by later saves).
 *
 * Honest limits: this only works where the provider lets us create a
 * sibling — a plain file path, a DocumentsContract tree/document whose
 * parent we can derive, or a MediaStore item with a relative path. A
 * single-document grant with no parent access cannot be backed up this
 * way; every failure is swallowed and the save proceeds without a backup
 * rather than being blocked.
 */
private fun backupOriginalOnce(context: Context, uri: Uri): Boolean = runCatching {
    val resolver = context.contentResolver
    val displayName = resolver.query(
        uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null
    )?.use { cursor ->
        if (cursor.moveToFirst()) {
            val name = if (cursor.isNull(0)) null else cursor.getString(0)
            val size = if (cursor.isNull(1)) -1L else cursor.getLong(1)
            name to size
        } else {
            null
        }
    }
    val originalName = displayName?.first?.substringAfterLast('/')
        ?.takeIf { it.isNotBlank() } ?: return false
    // Editable files are capped at 2 MB; refuse absurd backups.
    val knownSize = displayName?.second ?: -1L
    if (knownSize > 16_000_000L) return false
    val backupName = "$originalName.bak"

    fun copyOriginalTo(openTarget: () -> java.io.OutputStream?): Boolean {
        val input = resolver.openInputStream(uri) ?: return false
        val output = openTarget() ?: run { input.close(); return false }
        input.use { source ->
            output.use { sink ->
                source.copyTo(sink)
                sink.flush()
                runCatching { (sink as? java.io.FileOutputStream)?.fd?.sync() }
            }
        }
        return true
    }

    when {
        uri.scheme == "file" -> {
            val file = File(uri.path ?: return false)
            val backup = File(file.parentFile, backupName)
            if (!file.isFile || backup.exists()) {
                false
            } else {
                copyOriginalTo { java.io.FileOutputStream(backup) }
            }
        }
        DocumentsContract.isDocumentUri(context, uri) -> {
            val authority = uri.authority ?: return false
            val documentId = DocumentsContract.getDocumentId(uri)
            // External-storage style ids are "volume:relative/path"; the
            // parent id is the path without its last segment. Providers
            // with opaque ids simply fail here and no backup is made.
            val colon = documentId.indexOf(':')
            if (colon < 0) return false
            val volume = documentId.substring(0, colon)
            val path = documentId.substring(colon + 1)
            if (!path.contains('/')) return false
            val parentId = volume + ":" + path.substringBeforeLast('/')
            val parentUri = if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.buildDocumentUriUsingTree(uri, parentId)
            } else {
                DocumentsContract.buildDocumentUri(authority, parentId)
            }
            // One-time: skip when the .bak sibling already exists.
            val childrenUri = if (DocumentsContract.isTreeUri(uri)) {
                DocumentsContract.buildChildDocumentsUriUsingTree(uri, parentId)
            } else {
                DocumentsContract.buildChildDocumentsUri(authority, parentId)
            }
            val backupExists = runCatching {
                resolver.query(
                    childrenUri,
                    arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                    null, null, null
                )?.use { cursor ->
                    var found = false
                    while (cursor.moveToNext()) {
                        if (cursor.getString(0) == backupName) { found = true; break }
                    }
                    found
                } ?: false
            }.getOrDefault(false)
            if (backupExists) {
                false
            } else {
                val backupUri = DocumentsContract.createDocument(
                    resolver, parentUri, "application/octet-stream", backupName
                ) ?: return false
                copyOriginalTo { resolver.openOutputStream(backupUri, "wt") }
            }
        }
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            uri.authority == MediaStore.AUTHORITY -> {
            val relativePath = resolver.query(
                uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }?.takeIf { it.isNotBlank() } ?: return false
            // One-time: skip when a same-name .bak already sits alongside.
            val exists = resolver.query(
                MediaStore.Files.getContentUri("external"),
                arrayOf(MediaStore.Files.FileColumns._ID),
                "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND " +
                    "${MediaStore.Files.FileColumns.DISPLAY_NAME} = ?",
                arrayOf(relativePath, backupName), null
            )?.use { it.moveToFirst() } ?: false
            if (exists) {
                false
            } else {
                val values = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, backupName)
                    put(MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
                    put(MediaStore.Downloads.RELATIVE_PATH, relativePath)
                    put(MediaStore.Downloads.IS_PENDING, 1)
                }
                val backupUri = resolver.insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
                ) ?: return false
                val copied = copyOriginalTo { resolver.openOutputStream(backupUri, "wt") }
                if (copied) {
                    resolver.update(
                        backupUri,
                        ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                        null, null
                    )
                } else {
                    runCatching { resolver.delete(backupUri, null, null) }
                }
                copied
            }
        }
        else -> false
    }
}.getOrDefault(false)

/**
 * Writes [bytes] to [uri], truncating first ("wt"). Some providers reject the
 * "t" flag with IllegalArgumentException; only then fall back to "w" — and
 * the size verification afterwards catches a "w" that did not truncate.
 * When [backupOriginal] is set (save-back to the user's file), a one-time
 * ".bak" backup is attempted first (see [backupOriginalOnce]); its failure
 * never blocks the save. Returns true when a new backup was created.
 */
private fun writeBytesToUri(
    context: Context,
    uri: Uri,
    bytes: ByteArray,
    backupOriginal: Boolean = false
): Boolean {
    val backupCreated = if (backupOriginal) backupOriginalOnce(context, uri) else false
    val resolver = context.contentResolver
    val stream = try {
        resolver.openOutputStream(uri, "wt")
    } catch (unsupported: IllegalArgumentException) {
        resolver.openOutputStream(uri, "w")
    } ?: throw IllegalStateException("Cannot open the file for writing.")
    stream.use { output ->
        output.write(bytes)
        output.flush()
        // fsync when the stream exposes a file descriptor (plain files and
        // ParcelFileDescriptor-backed provider streams both do), so a
        // crash/power loss right after Save cannot leave a torn file.
        runCatching { (output as? java.io.FileOutputStream)?.fd?.sync() }
    }
    verifyWrittenSize(context, uri, bytes.size)
    return backupCreated
}

/** "notes.txt" -> "notes_partial.txt"; ".env" -> ".env_partial". */
private fun partialCopyName(displayName: String): String {
    val name = displayName.substringAfterLast('/').ifBlank { "document.txt" }
    val dot = name.lastIndexOf('.')
    return if (dot > 0) {
        name.substring(0, dot) + "_partial" + name.substring(dot)
    } else {
        name + "_partial"
    }
}

/**
 * Saves a copy into the Exports hub: Download/Pro File Manager/Documents via
 * MediaStore on Android 10+, app-specific Documents folder before that.
 * Returns a human-readable destination for the success message.
 */
private fun saveCopyToExports(
    context: Context,
    displayName: String,
    bytes: ByteArray
): String {
    val safeName = displayName.substringAfterLast('/').ifBlank { "document.txt" }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, safeName)
            put(MediaStore.Downloads.MIME_TYPE, textMimeTypeForName(safeName))
            put(
                MediaStore.Downloads.RELATIVE_PATH,
                "Download/Pro File Manager/$TEXT_EDITOR_EXPORT_CATEGORY"
            )
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val target = context.contentResolver.insert(
            MediaStore.Downloads.EXTERNAL_CONTENT_URI, values
        ) ?: throw IllegalStateException("Could not create the copy. Check storage space.")
        try {
            writeBytesToUri(context, target, bytes)
            val updated = context.contentResolver.update(
                target,
                ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) },
                null, null
            )
            if (updated <= 0) {
                throw IllegalStateException(
                    "Copy was written but could not be published (still pending)."
                )
            }
        } catch (failure: Throwable) {
            runCatching { context.contentResolver.delete(target, null, null) }
            throw failure
        }
        // MediaStore may rename on collision; report the actual name.
        val actualName = runCatching {
            context.contentResolver.query(
                target, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null
            )?.use { cursor ->
                if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getString(0) else null
            }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: safeName
        return "Download / Pro File Manager / $TEXT_EDITOR_EXPORT_CATEGORY / $actualName"
    }
    val folder = File(
        context.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS),
        "Pro File Manager/$TEXT_EDITOR_EXPORT_CATEGORY"
    )
    if (!folder.exists() && !folder.mkdirs()) {
        throw IllegalStateException("Could not create the Documents folder.")
    }
    var target = File(folder, safeName)
    if (target.exists()) {
        val base = safeName.substringBeforeLast('.', safeName)
        val ext = safeName.substringAfterLast('.', "")
        var index = 1
        while (target.exists()) {
            target = File(folder, if (ext.isEmpty()) "$base ($index)" else "$base ($index).$ext")
            index++
        }
    }
    java.io.FileOutputStream(target).use { output ->
        output.write(bytes)
        output.flush()
        runCatching { output.fd.sync() }
    }
    if (target.length() != bytes.size.toLong()) {
        throw IllegalStateException(
            "Save verification failed: wrote ${bytes.size} bytes but the " +
                "copy holds ${target.length()} bytes."
        )
    }
    return target.absolutePath
}

// ---------------------------------------------------------------------------
// Draft recovery (SharedPreferences, keyed by a hash of the URI)
// ---------------------------------------------------------------------------

private fun textDraftKey(uri: Uri): String {
    val digest = MessageDigest.getInstance("SHA-256")
        .digest(uri.toString().toByteArray(StandardCharsets.UTF_8))
    return "draft_" + digest.joinToString("") { "%02x".format(it) }
}

private data class TextDraft(val text: String, val savedAtMs: Long)

private fun readTextDraft(context: Context, uri: Uri): TextDraft? = runCatching {
    val prefs = context.getSharedPreferences(TEXT_EDITOR_DRAFT_PREFS, Context.MODE_PRIVATE)
    val text = prefs.getString(textDraftKey(uri), null) ?: return@runCatching null
    // Drafts written before timestamps existed report 0 (date unknown).
    TextDraft(text, prefs.getLong(textDraftKey(uri) + "_ts", 0L))
}.getOrNull()

private fun writeTextDraft(context: Context, uri: Uri, text: String) {
    runCatching {
        context.getSharedPreferences(TEXT_EDITOR_DRAFT_PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(textDraftKey(uri), text)
            .putLong(textDraftKey(uri) + "_ts", System.currentTimeMillis())
            .apply()
    }
}

/**
 * Clears the draft synchronously (commit): discard/save must not leave a
 * draft that a process death could resurrect as a restore prompt.
 */
private fun clearTextDraft(context: Context, uri: Uri) {
    runCatching {
        val prefs = context.getSharedPreferences(TEXT_EDITOR_DRAFT_PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(textDraftKey(uri)) || prefs.contains(textDraftKey(uri) + "_ts")) {
            prefs.edit()
                .remove(textDraftKey(uri))
                .remove(textDraftKey(uri) + "_ts")
                .commit()
        }
    }
}

private fun formatEditorBytes(bytes: Long): String {
    if (bytes < 0) return "Unknown size"
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do {
        value /= 1024.0; index++
    } while (value >= 1024.0 && index < units.lastIndex)
    return java.text.DecimalFormat("#,##0.##").format(value) + " " + units[index]
}

// ---------------------------------------------------------------------------
// Lightweight syntax highlighting (regex based, length-capped)
// ---------------------------------------------------------------------------

private data class TextHighlightColors(
    val keyword: Color,
    val string: Color,
    val number: Color,
    val comment: Color,
    val tag: Color,
    val findMatch: Color,
    val findCurrent: Color,
    val onFind: Color
)

private val highlightExtensions = setOf(
    "json", "xml", "html", "htm", "css", "js", "mjs", "ts", "tsx", "jsx",
    "kt", "kts", "java", "py", "c", "h", "cpp", "cc", "cxx", "hpp", "cs",
    "sh", "bash", "zsh", "yaml", "yml", "toml", "ini", "cfg", "conf",
    "properties", "gradle", "sql", "php", "rb", "go", "rs", "swift", "dart"
)

private val codeKeywords = setOf(
    "fun", "val", "var", "class", "object", "interface", "enum", "sealed",
    "data", "when", "if", "else", "for", "while", "do", "return", "break",
    "continue", "import", "package", "public", "private", "protected",
    "internal", "static", "final", "void", "int", "long", "float", "double",
    "boolean", "char", "byte", "short", "new", "this", "super", "extends",
    "implements", "throws", "try", "catch", "finally", "switch", "case",
    "default", "const", "let", "function", "async", "await", "export",
    "from", "typeof", "instanceof", "null", "true", "false", "def", "print",
    "None", "True", "False", "lambda", "with", "as", "pass", "raise",
    "struct", "namespace", "using", "override", "suspend", "init",
    "companion", "lateinit", "by", "in", "is", "out", "it", "echo", "then",
    "fi", "done", "select", "insert", "update", "delete", "where", "table"
)

private val keywordRegex = Regex("\\b[A-Za-z_][A-Za-z0-9_]*\\b")
private val numberRegex = Regex("\\b\\d+(\\.\\d+)?([eE][+-]?\\d+)?\\b")
private val doubleStringRegex = Regex("\"(\\\\.|[^\"\\\\\\n])*\"")
private val singleStringRegex = Regex("'(\\\\.|[^'\\\\\\n])*'")
private val templateStringRegex = Regex("`[^`]*`")
private val lineCommentRegex = Regex("//[^\\n]*")
private val blockCommentRegex = Regex("/\\*[\\s\\S]*?\\*/")
private val hashCommentRegex = Regex("#[^\\n]*")
private val htmlCommentRegex = Regex("<!--[\\s\\S]*?-->")
private val xmlTagRegex = Regex("</?[A-Za-z][A-Za-z0-9._-]*|/?>")
private val jsonKeyRegex = Regex("\"(\\\\.|[^\"\\\\\\n])*\"(?=\\s*:)")
private val cssPropertyRegex = Regex("(?m)^\\s*[A-Za-z-]+(?=\\s*:)")

/**
 * Builds the highlighted text. The result always has exactly the same length
 * as [text], so it is safe to use with OffsetMapping.Identity while editing.
 * Later styles win on overlap, so comments/strings are applied last.
 */
private fun buildHighlightedText(
    text: String,
    extension: String,
    findMatches: List<IntRange>,
    currentMatch: IntRange?,
    colors: TextHighlightColors
): AnnotatedString {
    if (text.isEmpty()) return AnnotatedString(text)
    val useSyntax = extension in highlightExtensions &&
        text.length <= TEXT_EDITOR_HIGHLIGHT_MAX_CHARS
    if (!useSyntax && findMatches.isEmpty()) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        if (useSyntax) {
            val hashComment = extension in setOf(
                "py", "sh", "bash", "zsh", "yaml", "yml", "toml", "ini",
                "cfg", "conf", "properties"
            )
            val markup = extension in setOf("xml", "html", "htm")
            fun paint(regex: Regex, style: SpanStyle, accept: (String) -> Boolean = { true }) {
                var count = 0
                for (match in regex.findAll(text)) {
                    if (count++ >= 4000) break
                    if (accept(match.value)) {
                        addStyle(style, match.range.first, match.range.last + 1)
                    }
                }
            }
            paint(numberRegex, SpanStyle(color = colors.number))
            if (!markup && extension != "json" && extension != "css") {
                paint(
                    keywordRegex,
                    SpanStyle(color = colors.keyword, fontWeight = FontWeight.Bold)
                ) { it in codeKeywords }
            }
            if (markup) paint(xmlTagRegex, SpanStyle(color = colors.tag, fontWeight = FontWeight.Bold))
            if (extension == "css") paint(cssPropertyRegex, SpanStyle(color = colors.keyword))
            paint(doubleStringRegex, SpanStyle(color = colors.string))
            if (extension !in setOf("json", "xml", "html", "htm")) {
                paint(singleStringRegex, SpanStyle(color = colors.string))
                paint(templateStringRegex, SpanStyle(color = colors.string))
            }
            if (extension == "json") {
                paint(jsonKeyRegex, SpanStyle(color = colors.keyword, fontWeight = FontWeight.Bold))
            }
            val commentStyle = SpanStyle(color = colors.comment, fontStyle = FontStyle.Italic)
            when {
                markup -> paint(htmlCommentRegex, commentStyle)
                hashComment -> paint(hashCommentRegex, commentStyle)
                extension != "json" -> {
                    paint(lineCommentRegex, commentStyle)
                    paint(blockCommentRegex, commentStyle)
                }
            }
        }
        // Find highlights sit on top of syntax colours.
        for (range in findMatches.take(2000)) {
            if (range.first >= 0 && range.last < text.length) {
                addStyle(
                    SpanStyle(background = colors.findMatch, color = colors.onFind),
                    range.first, range.last + 1
                )
            }
        }
        if (currentMatch != null &&
            currentMatch.first >= 0 && currentMatch.last < text.length
        ) {
            addStyle(
                SpanStyle(
                    background = colors.findCurrent,
                    color = colors.onFind,
                    fontWeight = FontWeight.Bold
                ),
                currentMatch.first, currentMatch.last + 1
            )
        }
    }
}

// ---------------------------------------------------------------------------
// Markdown preview (small, honest renderer: headings, emphasis, code,
// lists, blockquotes, rules, links shown as styled text)
// ---------------------------------------------------------------------------

private val markdownInlineRegex = Regex(
    "(\\*\\*[^*]+\\*\\*)|(\\*[^*\\n]+\\*)|(__[^_]+__)|(_[^_\\n]+_)|(`[^`\\n]+`)|(\\[[^\\]]+\\]\\([^)]+\\))"
)

private fun markdownInline(text: String, linkColor: Color): AnnotatedString {
    return buildAnnotatedString {
        var cursor = 0
        for (match in markdownInlineRegex.findAll(text)) {
            if (match.range.first > cursor) append(text.substring(cursor, match.range.first))
            val token = match.value
            when {
                token.startsWith("**") || token.startsWith("__") -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    append(token.substring(2, token.length - 2))
                    pop()
                }
                token.startsWith("`") -> {
                    pushStyle(SpanStyle(fontFamily = FontFamily.Monospace))
                    append(token.substring(1, token.length - 1))
                    pop()
                }
                token.startsWith("[") -> {
                    val label = token.substringAfter('[').substringBefore(']')
                    val url = token.substringAfter('(').substringBeforeLast(')')
                    pushStyle(
                        SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    )
                    append(label)
                    pop()
                    append(" ($url)")
                }
                else -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    append(token.substring(1, token.length - 1))
                    pop()
                }
            }
            cursor = match.range.last + 1
        }
        if (cursor < text.length) append(text.substring(cursor))
    }
}

@Composable
private fun TextEditorMarkdownCodeBlock(content: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            content,
            fontFamily = FontFamily.Monospace,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .horizontalScroll(rememberScrollState())
                .padding(12.dp)
        )
    }
}

private sealed interface TextEditorMarkdownBlock {
    data class Code(val content: String) : TextEditorMarkdownBlock
    data class Line(val text: String) : TextEditorMarkdownBlock
}

@Composable
private fun TextEditorMarkdownPreview(text: String, modifier: Modifier = Modifier) {
    val linkColor = MaterialTheme.colorScheme.primary
    // Parse into blocks once; LazyColumn only composes visible lines, so a
    // large markdown file does not compose every line up front.
    val blocks = remember(text) {
        val parsed = mutableListOf<TextEditorMarkdownBlock>()
        var inCodeBlock = false
        val codeBuffer = StringBuilder()
        for (rawLine in text.split('\n')) {
            val line = rawLine.trimEnd()
            if (line.trimStart().startsWith("```")) {
                if (inCodeBlock) {
                    parsed.add(
                        TextEditorMarkdownBlock.Code(codeBuffer.toString().trimEnd('\n'))
                    )
                    codeBuffer.clear()
                    inCodeBlock = false
                } else {
                    inCodeBlock = true
                }
                continue
            }
            if (inCodeBlock) {
                codeBuffer.append(line).append('\n')
            } else {
                parsed.add(TextEditorMarkdownBlock.Line(line))
            }
        }
        if (inCodeBlock && codeBuffer.isNotEmpty()) {
            parsed.add(TextEditorMarkdownBlock.Code(codeBuffer.toString().trimEnd('\n')))
        }
        parsed
    }
    SelectionContainer {
        LazyColumn(
            modifier,
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items(blocks) { block ->
                when (block) {
                    is TextEditorMarkdownBlock.Code ->
                        TextEditorMarkdownCodeBlock(block.content)
                    is TextEditorMarkdownBlock.Line -> {
                        val line = block.text
                val trimmed = line.trim()
                when {
                    trimmed.isEmpty() -> Spacer(Modifier.height(4.dp))
                    trimmed == "---" || trimmed == "***" || trimmed == "___" ->
                        HorizontalDivider(Modifier.padding(vertical = 6.dp))
                    trimmed.startsWith("#") -> {
                        val level = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                        val heading = trimmed.drop(level).trim()
                        Text(
                            markdownInline(heading, linkColor),
                            style = when (level) {
                                1 -> MaterialTheme.typography.headlineMedium
                                2 -> MaterialTheme.typography.headlineSmall
                                3 -> MaterialTheme.typography.titleLarge
                                else -> MaterialTheme.typography.titleMedium
                            },
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
                        )
                    }
                    trimmed.startsWith(">") -> Row(Modifier.fillMaxWidth()) {
                        Box(
                            Modifier
                                .width(3.dp)
                                .heightIn(min = 20.dp)
                                .background(MaterialTheme.colorScheme.primary)
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            markdownInline(trimmed.removePrefix(">").trim(), linkColor),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontStyle = FontStyle.Italic
                        )
                    }
                    trimmed.startsWith("- [ ] ") || trimmed.startsWith("- [x] ") ||
                        trimmed.startsWith("- [X] ") -> {
                        val done = !trimmed.startsWith("- [ ] ")
                        Row(Modifier.fillMaxWidth()) {
                            Text(if (done) "☑ " else "☐ ")
                            Text(
                                markdownInline(trimmed.drop(6), linkColor),
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") ||
                        trimmed.startsWith("+ ") -> Row(Modifier.fillMaxWidth()) {
                        Text("•  ")
                        Text(
                            markdownInline(trimmed.drop(2), linkColor),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Regex("^\\d+[.)]\\s+.*").matches(trimmed) -> Row(Modifier.fillMaxWidth()) {
                        Text(trimmed.substringBefore(' ') + "  ")
                        Text(
                            markdownInline(trimmed.substringAfter(' '), linkColor),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    trimmed.startsWith("|") -> Text(
                        trimmed,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.horizontalScroll(rememberScrollState())
                    )
                    else -> Text(
                        markdownInline(trimmed, linkColor),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
                    }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Editor screen
// ---------------------------------------------------------------------------

private sealed interface TextEditorLoadState {
    data object Loading : TextEditorLoadState
    data class Failed(val message: String) : TextEditorLoadState
    data class Binary(val sizeBytes: Long, val mime: String?) : TextEditorLoadState
    data class Ready(val result: TextLoadResult) : TextEditorLoadState
}

/**
 * Full-screen text/code editor dialog.
 *
 * @param uri SAF/content/file URI of the file. Save writes back to this URI.
 * @param displayName real file name shown in the top bar (never a raw id).
 * @param onClose called when the editor closes (after any save/discard choice).
 * @param fileSize optional known size in bytes, -1 when unknown.
 * @param mimeType optional known MIME type.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextEditorScreen(
    uri: Uri,
    displayName: String,
    onClose: () -> Unit,
    fileSize: Long = -1L,
    mimeType: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val settings = remember(context) {
        context.getSharedPreferences(TEXT_EDITOR_SETTINGS_PREFS, Context.MODE_PRIVATE)
    }

    var loadState by remember(uri) {
        mutableStateOf<TextEditorLoadState>(TextEditorLoadState.Loading)
    }
    var loadNonce by remember(uri) { mutableIntStateOf(0) }
    var value by remember(uri) { mutableStateOf(TextFieldValue("")) }
    var savedText by remember(uri) { mutableStateOf("") }
    var charsetName by remember(uri) { mutableStateOf("UTF-8") }
    var hadBom by remember(uri) { mutableStateOf(false) }
    var hadCrlf by remember(uri) { mutableStateOf(false) }
    var pendingDraft by remember(uri) { mutableStateOf<TextDraft?>(null) }
    var draftChecked by remember(uri) { mutableStateOf(false) }

    var wrapText by remember(uri) {
        mutableStateOf(settings.getBoolean("wrap", true))
    }
    var fontSize by remember(uri) {
        mutableFloatStateOf(settings.getFloat("font_size", 14f).coerceIn(10f, 28f))
    }
    var previewMode by remember(uri) { mutableStateOf(false) }
    var showFind by remember(uri) { mutableStateOf(false) }
    var findQuery by remember(uri) { mutableStateOf("") }
    var replaceText by remember(uri) { mutableStateOf("") }
    var matchCase by remember(uri) { mutableStateOf(false) }
    var menuOpen by remember(uri) { mutableStateOf(false) }
    var showExitConfirm by remember(uri) { mutableStateOf(false) }
    var saveError by remember(uri) { mutableStateOf<String?>(null) }
    var saving by remember(uri) { mutableStateOf(false) }
    var closeAfterCopy by remember(uri) { mutableStateOf(false) }
    var showCloseAfterCopy by remember(uri) { mutableStateOf(false) }

    val undoStack = remember(uri) { mutableStateListOf<TextFieldValue>() }
    val redoStack = remember(uri) { mutableStateListOf<TextFieldValue>() }
    var lastHistoryPushMs by remember(uri) { mutableLongStateOf(0L) }

    val ready = (loadState as? TextEditorLoadState.Ready)?.result
    // decodeWarning files are read-only too: saving would re-encode the
    // replacement characters and destroy the original non-UTF-8 bytes.
    val readOnly = ready?.truncated == true || ready?.decodeWarning == true
    val text = value.text
    val dirty = ready != null && !readOnly && text != savedText
    val extension = remember(displayName) {
        displayName.substringAfterLast('.', "").lowercase()
    }
    val isMarkdown = extension == "md" || extension == "markdown"

    fun showMessage(message: String) {
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    fun applyChange(
        newValue: TextFieldValue,
        recordHistory: Boolean = true,
        forceHistory: Boolean = false
    ) {
        if (recordHistory && newValue.text != value.text) {
            val now = System.currentTimeMillis()
            val bigChange = kotlin.math.abs(newValue.text.length - value.text.length) > 20 ||
                newValue.text.contains('\n') != value.text.contains('\n')
            // Debounce: one undo step per typing burst, not per keystroke.
            if (forceHistory || bigChange || now - lastHistoryPushMs > 700L ||
                undoStack.isEmpty()
            ) {
                undoStack.add(value)
                val cap = if (value.text.length > 50_000) 25 else 100
                while (undoStack.size > cap) undoStack.removeAt(0)
                lastHistoryPushMs = now
            }
            redoStack.clear()
        }
        value = newValue
    }

    fun undo() {
        if (undoStack.isEmpty()) return
        val previous = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(value)
        value = previous
        lastHistoryPushMs = 0L
    }

    fun redo() {
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(value)
        value = next
        lastHistoryPushMs = 0L
    }

    fun currentBytes(): ByteArray = encodeEditorText(text, charsetName, hadBom, hadCrlf)

    fun performSave(closeAfter: Boolean) {
        if (saving || readOnly || ready == null) return
        saving = true
        val bytes = currentBytes()
        val textAtSave = text
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { writeBytesToUri(context, uri, bytes, backupOriginal = true) }
            }
            saving = false
            result.onSuccess { backupCreated ->
                savedText = textAtSave
                if (value.text == textAtSave) {
                    clearTextDraft(context, uri)
                    showMessage(
                        if (backupCreated) {
                            "Saved • သိမ်းပြီးပါပြီ (one-time .bak backup kept beside the file)"
                        } else {
                            "Saved • သိမ်းပြီးပါပြီ"
                        }
                    )
                    if (closeAfter) onClose()
                } else {
                    // Typed during the save: those newer edits are not in
                    // the file. Keep them dirty, rewrite the draft, and
                    // never close over them.
                    writeTextDraft(context, uri, value.text)
                    showMessage(
                        "Saved, but newer edits are unsaved • " +
                            "သိမ်းပြီးသော်လည်း နောက်ထပ်ပြင်ဆင်ချက်များ မသိမ်းရသေးပါ"
                    )
                }
            }.onFailure { failure ->
                // Never lose edits silently: keep the current buffer as
                // the draft (not just the text at save start) and offer
                // copy destinations.
                writeTextDraft(context, uri, value.text)
                saveError = failure.message ?: "Unknown error"
            }
        }
    }

    fun performSaveToExports(closeAfter: Boolean) {
        if (saving) return
        saving = true
        val bytes = currentBytes()
        val textAtCopy = text
        val copyName = if (readOnly) partialCopyName(displayName) else displayName
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { saveCopyToExports(context, copyName, bytes) }
            }
            saving = false
            result.onSuccess { destination ->
                showMessage(
                    if (readOnly) {
                        "Partial copy saved to $destination — only the shown " +
                            "text; the original file is unchanged and longer. • " +
                            "ပြထားသောစာသားသာ ပါဝင်သည်၊ မူရင်းဖိုင် မပြောင်းပါ။"
                    } else {
                        "Copy saved to $destination • မိတ္တူ သိမ်းပြီးပါပြီ"
                    }
                )
                if (closeAfter) {
                    if (value.text == textAtCopy) {
                        showCloseAfterCopy = true
                    } else {
                        writeTextDraft(context, uri, value.text)
                        showMessage("Newer edits are not in the copy and remain unsaved.")
                    }
                }
            }.onFailure { failure ->
                showMessage("Could not save copy: ${failure.message ?: "unknown error"}")
            }
        }
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(textMimeTypeForName(displayName))
    ) { target ->
        if (target == null) {
            // Picker cancelled: release the in-flight flag taken at launch.
            saving = false
            closeAfterCopy = false
            return@rememberLauncherForActivityResult
        }
        // saving was set in launchSaveCopy and stays set through the write,
        // so no second save/copy can start concurrently.
        val bytes = currentBytes()
        val textAtCopy = text
        val shouldClose = closeAfterCopy
        closeAfterCopy = false
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { writeBytesToUri(context, target, bytes) }
            }
            saving = false
            result.onSuccess {
                showMessage(
                    if (readOnly) {
                        "Partial copy saved (_partial) — only the shown text; " +
                            "the original file is unchanged and longer. • " +
                            "ပြထားသောစာသားသာ ပါဝင်သည်၊ မူရင်းဖိုင် မပြောင်းပါ။"
                    } else {
                        "Copy saved • မိတ္တူ သိမ်းပြီးပါပြီ"
                    }
                )
                if (shouldClose) {
                    if (value.text == textAtCopy) {
                        showCloseAfterCopy = true
                    } else {
                        writeTextDraft(context, uri, value.text)
                        showMessage("Newer edits are not in the copy and remain unsaved.")
                    }
                }
            }.onFailure { failure ->
                showMessage("Could not save copy: ${failure.message ?: "unknown error"}")
            }
        }
    }

    fun launchSaveCopy(closeAfter: Boolean) {
        if (saving) return
        saving = true
        closeAfterCopy = closeAfter
        runCatching {
            createDocumentLauncher.launch(
                if (readOnly) partialCopyName(displayName) else displayName
            )
        }
            .onFailure {
                saving = false
                closeAfterCopy = false
                showMessage("No file picker available. Use Save to Exports instead.")
            }
    }

    fun requestClose() {
        if (saving) {
            showMessage("Saving… please wait • သိမ်းနေသည်၊ ခဏစောင့်ပါ")
            return
        }
        if (dirty) showExitConfirm = true else onClose()
    }

    // Load (and reload on retry).
    LaunchedEffect(uri, loadNonce) {
        loadState = TextEditorLoadState.Loading
        when (val outcome = loadTextFile(context, uri, fileSize)) {
            is TextLoadOutcome.Success -> {
                val result = outcome.result
                value = TextFieldValue(result.text)
                savedText = result.text
                charsetName = result.charsetName
                hadBom = result.hadBom
                hadCrlf = result.hadCrlf
                undoStack.clear()
                redoStack.clear()
                val draft = if (result.truncated || result.decodeWarning) null
                    else withContext(Dispatchers.IO) { readTextDraft(context, uri) }
                pendingDraft = draft?.takeIf { it.text != result.text }
                draftChecked = true
                loadState = TextEditorLoadState.Ready(result)
            }
            is TextLoadOutcome.Binary -> {
                draftChecked = true
                loadState = TextEditorLoadState.Binary(
                    sizeBytes = if (outcome.sizeBytes >= 0) outcome.sizeBytes else fileSize,
                    mime = outcome.mime ?: mimeType
                )
            }
            is TextLoadOutcome.Failure -> {
                draftChecked = true
                loadState = TextEditorLoadState.Failed(outcome.message)
            }
        }
    }

    // Draft autosave: debounced, only while there are unsaved edits.
    LaunchedEffect(text, dirty, draftChecked, pendingDraft) {
        if (!draftChecked || pendingDraft != null) return@LaunchedEffect
        if (dirty) {
            delay(900)
            withContext(Dispatchers.IO) { writeTextDraft(context, uri, text) }
        } else if (ready != null && !readOnly && !saving) {
            withContext(Dispatchers.IO) { clearTextDraft(context, uri) }
        }
    }

    // Back press: confirm first when there are unsaved changes. When clean,
    // the Dialog's own dismiss handling closes the editor.
    BackHandler(enabled = dirty || saving) { requestClose() }

    // Find matches.
    val findMatches = remember(text, findQuery, matchCase, showFind) {
        if (!showFind || findQuery.isEmpty()) {
            emptyList()
        } else {
            val found = mutableListOf<IntRange>()
            var from = 0
            while (from <= text.length - findQuery.length && found.size < 5000) {
                val index = text.indexOf(findQuery, from, ignoreCase = !matchCase)
                if (index < 0) break
                found.add(index until index + findQuery.length)
                from = index + findQuery.length
            }
            found
        }
    }
    val currentMatch = findMatches.firstOrNull {
        it.first == value.selection.start && it.last + 1 == value.selection.end
    }
    val currentMatchIndex = if (currentMatch == null) -1 else findMatches.indexOf(currentMatch)

    val verticalScroll = rememberScrollState()
    val density = LocalDensity.current
    fun scrollToOffset(offset: Int) {
        val line = text.take(offset.coerceIn(0, text.length)).count { it == '\n' }
        val lineHeightPx = with(density) { (fontSize * 1.45f).sp.toPx() }
        scope.launch {
            verticalScroll.animateScrollTo(
                (line * lineHeightPx - lineHeightPx * 3).toInt().coerceAtLeast(0)
            )
        }
    }

    fun goToMatch(range: IntRange) {
        value = value.copy(selection = TextRange(range.first, range.last + 1))
        scrollToOffset(range.first)
    }

    fun findNext() {
        if (findMatches.isEmpty()) return
        val next = findMatches.firstOrNull { it.first > value.selection.start }
            ?: findMatches.first()
        goToMatch(next)
    }

    fun findPrevious() {
        if (findMatches.isEmpty()) return
        val previous = findMatches.lastOrNull { it.first < value.selection.start }
            ?: findMatches.last()
        goToMatch(previous)
    }

    fun replaceCurrent() {
        if (readOnly || saving || findQuery.isEmpty()) return
        val selection = value.selection
        val selected = if (selection.start in 0..text.length &&
            selection.end in selection.start..text.length
        ) text.substring(selection.start, selection.end) else ""
        if (selected.equals(findQuery, ignoreCase = !matchCase)) {
            val newText = text.replaceRange(selection.start, selection.end, replaceText)
            val cursor = selection.start + replaceText.length
            applyChange(
                TextFieldValue(newText, TextRange(cursor)),
                recordHistory = true, forceHistory = true
            )
            lastHistoryPushMs = 0L
            // Move to the following match in the updated text.
            val index = newText.indexOf(findQuery, cursor, ignoreCase = !matchCase)
            if (index >= 0) {
                value = value.copy(selection = TextRange(index, index + findQuery.length))
                scrollToOffset(index)
            }
        } else {
            findNext()
        }
    }

    fun replaceAll() {
        if (readOnly || saving || findQuery.isEmpty()) return
        val builder = StringBuilder()
        var from = 0
        var count = 0
        while (true) {
            val index = text.indexOf(findQuery, from, ignoreCase = !matchCase)
            if (index < 0) break
            builder.append(text, from, index).append(replaceText)
            from = index + findQuery.length
            count++
        }
        if (count == 0) {
            showMessage("No matches to replace.")
            return
        }
        builder.append(text, from, text.length)
        applyChange(
            TextFieldValue(builder.toString(), TextRange(0)),
            recordHistory = true, forceHistory = true
        )
        lastHistoryPushMs = 0L
        showMessage("Replaced $count occurrence(s) • အစားထိုးပြီးပါပြီ")
    }

    Dialog(
        onDismissRequest = { requestClose() },
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Surface(
            Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
            color = MaterialTheme.colorScheme.background
        ) {
            Scaffold(
                snackbarHost = { SnackbarHost(snackbarHostState) },
                topBar = {
                    TopAppBar(
                        title = {
                            Column {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        displayName,
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                    if (dirty) {
                                        Spacer(Modifier.width(6.dp))
                                        Box(
                                            Modifier
                                                .size(9.dp)
                                                .background(
                                                    MaterialTheme.colorScheme.primary,
                                                    CircleShape
                                                )
                                        )
                                    }
                                }
                                Text(
                                    when {
                                        readOnly -> "Read-only preview • ဖတ်ရန်သာ"
                                        dirty -> "Unsaved changes • မသိမ်းရသေးပါ"
                                        ready != null -> ready.encodingLabel +
                                            if (ready.sizeBytes >= 0) {
                                                " • " + formatEditorBytes(ready.sizeBytes)
                                            } else ""
                                        else -> "Text editor • စာသားတည်းဖြတ်"
                                    },
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1
                                )
                            }
                        },
                        navigationIcon = {
                            IconButton(onClick = { requestClose() }) {
                                Icon(Icons.Default.ArrowBack, "Close editor")
                            }
                        },
                        actions = {
                            // Capped at Search / Save / overflow so the
                            // title keeps its width on narrow phones;
                            // undo/redo/preview live in the overflow menu.
                            if (ready != null && !previewMode) {
                                IconButton(
                                    onClick = {
                                        showFind = !showFind
                                        if (!showFind) findQuery = ""
                                    }
                                ) { Icon(Icons.Default.Search, "Find and replace") }
                            }
                            if (ready != null && !readOnly) {
                                IconButton(
                                    onClick = { performSave(closeAfter = false) },
                                    enabled = dirty && !saving
                                ) {
                                    if (saving) {
                                        CircularProgressIndicator(
                                            Modifier.size(20.dp), strokeWidth = 2.dp
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.Save, "Save",
                                            tint = if (dirty) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onSurfaceVariant
                                            }
                                        )
                                    }
                                }
                            }
                            if (ready != null) {
                                Box {
                                    IconButton(onClick = { menuOpen = true }) {
                                        Icon(Icons.Default.MoreVert, "More options")
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false }
                                    ) {
                                        if (!previewMode) {
                                            DropdownMenuItem(
                                                text = { Text("Undo • နောက်ပြန်") },
                                                leadingIcon = { Icon(Icons.Default.Undo, null) },
                                                enabled = undoStack.isNotEmpty() && !readOnly && !saving,
                                                onClick = { menuOpen = false; undo() }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("Redo • ရှေ့ပြန်") },
                                                leadingIcon = { Icon(Icons.Default.Redo, null) },
                                                enabled = redoStack.isNotEmpty() && !readOnly && !saving,
                                                onClick = { menuOpen = false; redo() }
                                            )
                                            HorizontalDivider()
                                        }
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    (if (wrapText) "✓ " else "") +
                                                        "Word wrap • စာကြောင်းချိုး"
                                                )
                                            },
                                            leadingIcon = {
                                                Icon(Icons.Default.WrapText, null)
                                            },
                                            onClick = {
                                                wrapText = !wrapText
                                                settings.edit().putBoolean("wrap", wrapText).apply()
                                                menuOpen = false
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Font size +  (${fontSize.toInt()} sp)") },
                                            leadingIcon = { Icon(Icons.Default.Add, null) },
                                            onClick = {
                                                fontSize = (fontSize + 1f).coerceAtMost(28f)
                                                settings.edit()
                                                    .putFloat("font_size", fontSize).apply()
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Font size −  (${fontSize.toInt()} sp)") },
                                            leadingIcon = { Icon(Icons.Default.Remove, null) },
                                            onClick = {
                                                fontSize = (fontSize - 1f).coerceAtLeast(10f)
                                                settings.edit()
                                                    .putFloat("font_size", fontSize).apply()
                                            }
                                        )
                                        if (isMarkdown) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        if (previewMode) {
                                                            "Edit markdown • တည်းဖြတ်ရန်"
                                                        } else {
                                                            "Preview markdown • အစမ်းကြည့်ရန်"
                                                        }
                                                    )
                                                },
                                                leadingIcon = {
                                                    Icon(Icons.Default.Preview, null)
                                                },
                                                onClick = {
                                                    previewMode = !previewMode
                                                    menuOpen = false
                                                }
                                            )
                                        }
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("Save a copy… • မိတ္တူသိမ်းရန်") },
                                            leadingIcon = { Icon(Icons.Default.SaveAs, null) },
                                            enabled = !saving,
                                            onClick = {
                                                menuOpen = false
                                                launchSaveCopy(closeAfter = false)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = {
                                                Text("Save copy to Exports • Exports သို့ သိမ်းရန်")
                                            },
                                            leadingIcon = { Icon(Icons.Default.Download, null) },
                                            enabled = !saving,
                                            onClick = {
                                                menuOpen = false
                                                performSaveToExports(closeAfter = false)
                                            }
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        )
                    )
                },
                bottomBar = {
                    if (ready != null) {
                        val cursor = value.selection.start.coerceIn(0, text.length)
                        val lineCount = remember(text) { text.count { it == '\n' } + 1 }
                        val wordCount = remember(text) {
                            if (text.isBlank()) 0
                            else text.trim().split(Regex("\\s+")).size
                        }
                        val cursorLine = remember(text, cursor) {
                            text.take(cursor).count { it == '\n' } + 1
                        }
                        val cursorColumn = remember(text, cursor) {
                            if (cursor == 0) 1 else cursor - text.lastIndexOf('\n', cursor - 1)
                        }
                        Surface(color = MaterialTheme.colorScheme.surfaceVariant) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 14.dp, vertical = 7.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                            ) {
                                Text(
                                    "Ln $cursorLine, Col $cursorColumn",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "$lineCount lines • စာကြောင်း",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    "$wordCount words • စကားလုံး",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    "${text.length} chars",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    ready.encodingLabel,
                                    style = MaterialTheme.typography.labelSmall
                                )
                                Text(
                                    if (wrapText) "Wrap on" else "Wrap off",
                                    style = MaterialTheme.typography.labelSmall
                                )
                                if (readOnly) {
                                    Text(
                                        "READ-ONLY",
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }
            ) { innerPadding ->
                Column(
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                        .imePadding()
                ) {
                    when (val state = loadState) {
                        is TextEditorLoadState.Loading -> Box(
                            Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                CircularProgressIndicator()
                                Spacer(Modifier.height(12.dp))
                                Text("Opening file… • ဖိုင်ဖွင့်နေသည်")
                            }
                        }
                        is TextEditorLoadState.Failed -> Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.ErrorOutline, null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(56.dp)
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                state.message,
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(20.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = { loadNonce++ }) {
                                    Text("Retry • ပြန်ကြိုးစားရန်")
                                }
                                Button(onClick = onClose) { Text("Close • ပိတ်ရန်") }
                            }
                        }
                        is TextEditorLoadState.Binary -> Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                Icons.Default.Description, null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(Modifier.height(14.dp))
                            Text(
                                displayName,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "This is a binary file, not editable text.\n" +
                                    "ဤဖိုင်သည် စာသားဖိုင် မဟုတ်ပါ၊ တည်းဖြတ်၍မရပါ။",
                                style = MaterialTheme.typography.bodyMedium,
                                textAlign = TextAlign.Center
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                listOfNotNull(
                                    state.mime,
                                    if (state.sizeBytes >= 0) {
                                        formatEditorBytes(state.sizeBytes)
                                    } else null
                                ).joinToString(" • "),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(22.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                OutlinedButton(onClick = {
                                    runCatching {
                                        val intent = Intent(Intent.ACTION_VIEW)
                                            .setDataAndType(uri, state.mime ?: "*/*")
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                        context.startActivity(
                                            Intent.createChooser(intent, "Open with")
                                        )
                                    }.onFailure {
                                        showMessage("No compatible app found.")
                                    }
                                }) {
                                    Icon(Icons.Default.OpenInNew, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Open with…")
                                }
                                Button(onClick = onClose) { Text("Close • ပိတ်ရန်") }
                            }
                        }
                        is TextEditorLoadState.Ready -> {
                            if (state.result.truncated) {
                                Surface(
                                    color = MaterialTheme.colorScheme.errorContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            Icons.Default.Lock, null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            "Large file (${formatEditorBytes(state.result.sizeBytes)}): " +
                                                "showing the first ${text.length} characters, read-only, " +
                                                "so the original cannot be damaged. • " +
                                                "ဖိုင်ကြီးသောကြောင့် ဖတ်ရန်သာ ပြထားသည်။",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                            if (state.result.decodeWarning) {
                                Surface(
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        "Some characters are not valid ${state.result.encodingLabel} " +
                                            "and are shown as �. Read-only: saving is disabled " +
                                            "so the original bytes cannot be destroyed. • " +
                                            "အချို့စာလုံးများ ပျက်နေသောကြောင့် ဖတ်ရန်သာ ပြထားသည်။",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        modifier = Modifier.padding(
                                            horizontal = 14.dp, vertical = 9.dp
                                        )
                                    )
                                }
                            }

                            if (showFind && !previewMode) {
                                val findFocus = remember { FocusRequester() }
                                LaunchedEffect(Unit) {
                                    runCatching { findFocus.requestFocus() }
                                }
                                Surface(
                                    color = MaterialTheme.colorScheme.surfaceVariant,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = findQuery,
                                                onValueChange = { query ->
                                                    findQuery = query
                                                    if (query.isNotEmpty()) {
                                                        val index = text.indexOf(
                                                            query,
                                                            value.selection.start
                                                                .coerceIn(0, text.length),
                                                            ignoreCase = !matchCase
                                                        ).let {
                                                            if (it >= 0) it else text.indexOf(
                                                                query, 0, ignoreCase = !matchCase
                                                            )
                                                        }
                                                        if (index >= 0) {
                                                            value = value.copy(
                                                                selection = TextRange(
                                                                    index, index + query.length
                                                                )
                                                            )
                                                        }
                                                    }
                                                },
                                                label = { Text("Find • ရှာရန်") },
                                                singleLine = true,
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .focusRequester(findFocus)
                                            )
                                            Text(
                                                if (findQuery.isEmpty()) "" else
                                                    "${if (currentMatchIndex >= 0) currentMatchIndex + 1 else 0}" +
                                                        // Search stops at 5,000 matches.
                                                        if (findMatches.size >= 5000) "/5000+"
                                                        else "/${findMatches.size}",
                                                style = MaterialTheme.typography.labelMedium,
                                                modifier = Modifier.widthIn(min = 44.dp),
                                                textAlign = TextAlign.Center
                                            )
                                            IconButton(
                                                onClick = { findPrevious() },
                                                enabled = findMatches.isNotEmpty()
                                            ) {
                                                Icon(Icons.Default.KeyboardArrowUp, "Previous match")
                                            }
                                            IconButton(
                                                onClick = { findNext() },
                                                enabled = findMatches.isNotEmpty()
                                            ) {
                                                Icon(Icons.Default.KeyboardArrowDown, "Next match")
                                            }
                                            IconButton(onClick = {
                                                showFind = false
                                                findQuery = ""
                                            }) { Icon(Icons.Default.Close, "Close find") }
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = replaceText,
                                                onValueChange = { replaceText = it },
                                                label = { Text("Replace • အစားထိုးရန်") },
                                                singleLine = true,
                                                enabled = !readOnly,
                                                modifier = Modifier.weight(1f)
                                            )
                                            TextButton(
                                                onClick = { matchCase = !matchCase }
                                            ) {
                                                Text(
                                                    "Aa",
                                                    fontWeight = if (matchCase) {
                                                        FontWeight.Bold
                                                    } else FontWeight.Normal,
                                                    color = if (matchCase) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    }
                                                )
                                            }
                                            TextButton(
                                                onClick = { replaceCurrent() },
                                                enabled = !readOnly && !saving && findQuery.isNotEmpty()
                                            ) { Text("Replace") }
                                            TextButton(
                                                onClick = { replaceAll() },
                                                enabled = !readOnly && !saving && findQuery.isNotEmpty()
                                            ) { Text("All") }
                                        }
                                    }
                                }
                            }

                            if (previewMode && isMarkdown) {
                                TextEditorMarkdownPreview(
                                    text = text,
                                    modifier = Modifier.fillMaxSize()
                                )
                            } else {
                                TextEditorBody(
                                    value = value,
                                    onValueChange = { applyChange(it) },
                                    readOnly = readOnly || saving,
                                    wrapText = wrapText,
                                    fontSize = fontSize,
                                    extension = extension,
                                    findMatches = if (showFind) findMatches else emptyList(),
                                    currentMatch = if (showFind) currentMatch else null,
                                    verticalScroll = verticalScroll,
                                    modifier = Modifier.weight(1f).fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // Draft restore prompt.
    pendingDraft?.let { draft ->
        AlertDialog(
            onDismissRequest = { /* must choose */ },
            title = { Text("Unsaved draft found • မသိမ်းရသေးသော မူကြမ်း") },
            text = {
                val draftDate = if (draft.savedAtMs > 0L) {
                    java.text.SimpleDateFormat(
                        "dd MMM yyyy • HH:mm", java.util.Locale.getDefault()
                    ).format(java.util.Date(draft.savedAtMs))
                } else {
                    "date unknown"
                }
                Text(
                    "An earlier unsaved version of \"$displayName\" was kept on this " +
                        "device (${draft.text.length} characters, draft saved " +
                        "$draftDate). Restore it, or discard " +
                        "it and keep the file as saved?\n" +
                        "အရင်က မသိမ်းရသေးသော စာသားကို ပြန်ယူမလား၊ ပယ်ဖျက်မလား။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    // Force an undo step so restore itself can be undone.
                    applyChange(
                        TextFieldValue(draft.text, TextRange(0)),
                        recordHistory = true, forceHistory = true
                    )
                    lastHistoryPushMs = 0L
                    pendingDraft = null
                    showMessage("Draft restored • မူကြမ်း ပြန်ယူပြီးပါပြီ")
                }) { Text("Restore • ပြန်ယူရန်") }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingDraft = null
                    scope.launch(Dispatchers.IO) { clearTextDraft(context, uri) }
                }) { Text("Discard • ပယ်ဖျက်ရန်") }
            }
        )
    }

    // Exit with unsaved changes.
    if (showExitConfirm) {
        AlertDialog(
            onDismissRequest = { showExitConfirm = false },
            title = { Text("Unsaved changes • မသိမ်းရသေးပါ") },
            text = {
                Text(
                    "\"$displayName\" has unsaved changes. Save them before closing?\n" +
                        "မပိတ်ခင် သိမ်းမလား။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showExitConfirm = false
                    performSave(closeAfter = true)
                }) { Text("Save & close • သိမ်းပြီး ပိတ်ရန်") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        showExitConfirm = false
                        clearTextDraft(context, uri)
                        onClose()
                    }) { Text("Discard • မသိမ်းဘဲ ပိတ်ရန်") }
                    TextButton(onClick = { showExitConfirm = false }) {
                        Text("Cancel • မလုပ်တော့ပါ")
                    }
                }
            }
        )
    }

    // Save-back failure: offer copy destinations, keep the edits.
    saveError?.let { error ->
        AlertDialog(
            onDismissRequest = { saveError = null },
            title = { Text("Could not save to the original file") },
            text = {
                Text(
                    "$error\n\nYour edits are still here and kept as a draft. " +
                        "Save a copy instead?\n" +
                        "မူရင်းဖိုင်သို့ သိမ်း၍မရပါ။ တည်းဖြတ်ထားသည်များ မပျောက်ပါ၊ မိတ္တူသိမ်းနိုင်သည်။"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    saveError = null
                    launchSaveCopy(closeAfter = true)
                }) { Text("Save a copy…") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        saveError = null
                        performSaveToExports(closeAfter = true)
                    }) { Text("Save to Exports") }
                    TextButton(onClick = { saveError = null }) {
                        Text("Keep editing")
                    }
                }
            }
        )
    }

    if (showCloseAfterCopy) {
        AlertDialog(
            onDismissRequest = { showCloseAfterCopy = false },
            title = { Text("Copy saved • မိတ္တူ သိမ်းပြီးပါပြီ") },
            text = {
                Text(
                    "The copy is saved, but the original file was not changed. " +
                        "Close the editor now?"
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showCloseAfterCopy = false
                    clearTextDraft(context, uri)
                    onClose()
                }) { Text("Close • ပိတ်ရန်") }
            },
            dismissButton = {
                TextButton(onClick = { showCloseAfterCopy = false }) {
                    Text("Keep editing")
                }
            }
        )
    }
}

/**
 * Editor surface: line-number gutter + monospace field sharing one vertical
 * scroll, so numbers can never drift from their lines. The gutter is built
 * from the field's own text layout, so wrapped lines get a blank gutter row
 * and the next logical line number stays aligned.
 */
@Composable
private fun TextEditorBody(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    readOnly: Boolean,
    wrapText: Boolean,
    fontSize: Float,
    extension: String,
    findMatches: List<IntRange>,
    currentMatch: IntRange?,
    verticalScroll: androidx.compose.foundation.ScrollState,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val text = value.text
    var layoutResult by remember { mutableStateOf<TextLayoutResult?>(null) }

    val highlightColors = remember(colorScheme) {
        TextHighlightColors(
            keyword = colorScheme.primary,
            string = colorScheme.secondary,
            number = colorScheme.tertiary,
            comment = colorScheme.onSurfaceVariant,
            tag = colorScheme.primary,
            findMatch = colorScheme.secondaryContainer,
            findCurrent = colorScheme.primaryContainer,
            onFind = colorScheme.onSecondaryContainer
        )
    }
    val annotated = remember(text, extension, findMatches, currentMatch, highlightColors) {
        buildHighlightedText(text, extension, findMatches, currentMatch, highlightColors)
    }
    val visualTransformation = remember(annotated) {
        VisualTransformation { input ->
            // Guard against IME composition text differing from the buffer:
            // identity mapping is only valid for identical text.
            if (input.text == annotated.text) {
                TransformedText(annotated, OffsetMapping.Identity)
            } else {
                TransformedText(input, OffsetMapping.Identity)
            }
        }
    }

    val lineCount = remember(text) { text.count { it == '\n' } + 1 }
    val gutterText = remember(layoutResult, text, lineCount) {
        val layout = layoutResult
        if (layout != null && layout.layoutInput.text.text == text && layout.lineCount > 0) {
            val builder = StringBuilder()
            var logicalLine = 0
            for (visualLine in 0 until layout.lineCount) {
                val start = layout.getLineStart(visualLine)
                val isLogicalStart = start == 0 ||
                    (start in 1..text.length && text[start - 1] == '\n')
                if (visualLine > 0) builder.append('\n')
                if (isLogicalStart) {
                    logicalLine++
                    builder.append(logicalLine)
                }
            }
            builder.toString()
        } else {
            (1..lineCount).joinToString("\n")
        }
    }
    val gutterWidth = (lineCount.toString().length * fontSize * 0.62f + 22f).dp
    val editorTextStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = fontSize.sp,
        lineHeight = (fontSize * 1.45f).sp,
        color = colorScheme.onSurface
    )
    val horizontalScroll = rememberScrollState()

    BoxWithConstraints(modifier.background(colorScheme.surface)) {
        val viewportHeight = maxHeight
        val viewportWidth = maxWidth
        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(verticalScroll)
        ) {
            Row(Modifier.fillMaxWidth().heightIn(min = viewportHeight)) {
                Text(
                    gutterText,
                    style = editorTextStyle.copy(
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.End
                    ),
                    modifier = Modifier
                        .width(gutterWidth)
                        .heightIn(min = viewportHeight)
                        .background(colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .padding(start = 6.dp, end = 8.dp, top = 12.dp, bottom = 24.dp)
                )
                Box(
                    Modifier
                        .weight(1f)
                        .heightIn(min = viewportHeight)
                        .then(
                            if (wrapText) Modifier
                            else Modifier.horizontalScroll(horizontalScroll)
                        )
                ) {
                    BasicTextField(
                        value = value,
                        onValueChange = onValueChange,
                        readOnly = readOnly,
                        textStyle = editorTextStyle,
                        visualTransformation = visualTransformation,
                        // Always keep the latest layout: same line count
                        // and text can still mean different wrap points
                        // (font/wrap/width change), and the gutter must
                        // follow the field exactly.
                        onTextLayout = { result -> layoutResult = result },
                        cursorBrush = SolidColor(colorScheme.primary),
                        keyboardOptions = KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            // autoCorrect (not autoCorrectEnabled): the latter
                            // may not exist in Foundation 1.7.6 (BOM 2024.12.01);
                            // autoCorrect compiles on both old and new versions.
                            autoCorrect = false,
                            keyboardType = KeyboardType.Text
                        ),
                        modifier = Modifier
                            // Wrap off: infinite width from horizontalScroll stops
                            // line wrapping; widthIn keeps short files full-width.
                            .then(
                                if (wrapText) Modifier.fillMaxWidth()
                                else Modifier.widthIn(min = viewportWidth - gutterWidth)
                            )
                            .heightIn(min = viewportHeight)
                            .padding(start = 12.dp, end = 24.dp, top = 12.dp, bottom = 24.dp)
                    )
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Create-new-file dialog
// ---------------------------------------------------------------------------

/**
 * Name dialog for creating a new text file. The integrator creates the empty
 * file (e.g. DocumentFile.createFile(textMimeTypeForName(name), name) in the
 * current folder, or a CreateDocument contract) and then opens it with
 * [TextEditorScreen]. [onCreate] receives the full validated file name,
 * including its extension.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CreateTextFileDialog(
    onDismiss: () -> Unit,
    onCreate: (name: String) -> Unit,
    initialName: String = ""
) {
    val extensionChoices = listOf("txt", "md", "log", "json", "csv", "srt")
    var name by remember { mutableStateOf(initialName) }
    var chosenExtension by remember { mutableStateOf("txt") }

    val trimmed = name.trim()
    val typedExtension = trimmed.substringAfterLast('.', "").lowercase()
    val hasTypedExtension = typedExtension.isNotEmpty() &&
        typedExtension != trimmed.lowercase()
    val fullName = when {
        trimmed.isEmpty() -> ""
        hasTypedExtension -> trimmed
        else -> "$trimmed.$chosenExtension"
    }
    val error = if (trimmed.isEmpty()) null else textFileNameError(trimmed)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("New text file • စာသားဖိုင်အသစ်") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("File name • ဖိုင်အမည်") },
                    placeholder = { Text("notes") },
                    singleLine = true,
                    isError = error != null,
                    supportingText = {
                        Text(
                            error ?: if (fullName.isEmpty()) {
                                "The file will be created empty, then opened for editing."
                            } else {
                                "Will create: $fullName"
                            }
                        )
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Type • အမျိုးအစား",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    extensionChoices.forEach { ext ->
                        FilterChip(
                            selected = if (hasTypedExtension) {
                                typedExtension == ext
                            } else {
                                chosenExtension == ext
                            },
                            onClick = {
                                chosenExtension = ext
                                if (hasTypedExtension) {
                                    name = trimmed.substringBeforeLast('.')
                                }
                            },
                            label = { Text(".$ext") }
                        )
                    }
                }
                Text(
                    "Other text types (.kt, .py, .xml, .yaml…) can be typed " +
                        "directly in the name. • အခြားအမျိုးအစားများကို အမည်တွင် တိုက်ရိုက်ရိုက်နိုင်သည်။",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = trimmed.isNotEmpty() && error == null,
                onClick = { onCreate(fullName) }
            ) { Text("Create • ဖန်တီးရန်") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel • မလုပ်တော့ပါ") }
        }
    )
}
