package com.profilemanager

import android.provider.MediaStore
import android.content.ContentUris
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.InsertDriveFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
internal fun GlobalSearchDialog(
    onDismiss: () -> Unit,
    onOpenFile: (BrowserItem) -> Unit
) {
    val context = LocalContext.current
    var query by remember { mutableStateOf("") }
    var results by remember { mutableStateOf<List<BrowserItem>>(emptyList()) }
    var searching by remember { mutableStateOf(false) }
    var searched by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        val term = query.trim()
        results = emptyList()
        error = null
        searched = false
        if (term.length < 2) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(300)
        val outcome = withContext(Dispatchers.IO) {
            runCatching {
                val projection = mutableListOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.MIME_TYPE,
                    MediaStore.MediaColumns.SIZE,
                    MediaStore.MediaColumns.DATE_MODIFIED
                )
                val hasRelativePath = android.os.Build.VERSION.SDK_INT >=  Q_API
                if (hasRelativePath) projection.add(MediaStore.MediaColumns.RELATIVE_PATH)
                val collection = MediaStore.Files.getContentUri("external")
                val found = mutableListOf<BrowserItem>()
                context.contentResolver.query(
                    collection,
                    projection.toTypedArray(),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?",
                    arrayOf("%${term.replace("%", "\\%").replace("_", "\\_")}%"),
                    "${MediaStore.MediaColumns.DISPLAY_NAME} COLLATE NOCASE ASC"
                )?.use { cursor ->
                    val idIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                    val nameIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                    val mimeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                    val sizeIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                    val modifiedIndex = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                    val pathIndex = if (hasRelativePath) cursor.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH) else -1
                    while (cursor.moveToNext() && found.size < 200) {
                        val id = cursor.getLong(idIndex)
                        val name = cursor.getString(nameIndex) ?: continue
                        val uri = ContentUris.withAppendedId(collection, id)
                        val doc = DocumentFile.fromSingleUri(context, uri) ?: continue
                        val path = if (pathIndex >= 0) cursor.getString(pathIndex).orEmpty() else "Shared storage"
                        found.add(BrowserItem(doc, false, cursor.getLong(sizeIndex).coerceAtLeast(0L), cursor.getLong(modifiedIndex) * 1000L, cursor.getString(mimeIndex)))
                    }
                }
                found
            }
        }
        outcome.onSuccess { results = it }.onFailure { error = it.message ?: "Search failed" }
        searching = false
        searched = true
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Global Search") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text("Search all indexed shared files") },
                    leadingIcon = { Icon(Icons.Default.Search, null) }
                )
                Text("Searches indexed files in shared storage. Results are limited to 200.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                when {
                    searching -> Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    error != null -> Text("Search error: $error", color = MaterialTheme.colorScheme.error)
                    query.trim().length < 2 -> Text("Enter at least 2 characters to search.")
                    searched && results.isEmpty() -> Text("No matching indexed files found.")
                    else -> LazyColumn(Modifier.weight(1f, fill = false)) {
                        items(results, key = { it.doc.uri.toString() }) { item ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onOpenFile(item) }.padding(vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Default.InsertDriveFile, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(item.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${formatBytes(item.size)} • ${item.mimeType ?: "File"}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            HorizontalDivider()
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

private const val Q_API = 29
