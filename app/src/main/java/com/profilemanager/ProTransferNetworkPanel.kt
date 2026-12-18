package com.profilemanager

import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

@Composable
fun ProTransferNetworkPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val network = remember(context) { ProTransferNetwork(context.applicationContext) }
    val main = remember { Handler(Looper.getMainLooper()) }
    var peers by remember { mutableStateOf<List<ProTransferNetwork.Peer>>(emptyList()) }
    var session by remember { mutableStateOf<ProTransferNetwork.Session?>(null) }
    var destination by remember { mutableStateOf<Uri?>(null) }
    var transferId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var progress by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(0L) }
    var status by remember { mutableStateOf("Same Wi-Fi network မှာရှိတဲ့ trusted device ကို ရှာနိုင်ပါတယ်။") }
    var busy by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf(network.history()) }
    var activeRecord by remember { mutableStateOf<ProTransferNetwork.TransferRecord?>(null) }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val active = session
        if (uri != null && active != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            val sourceName = DocumentFile.fromSingleUri(context, uri)?.name ?: "file"
            val sourceSize = DocumentFile.fromSingleUri(context, uri)?.length() ?: 0L
            network.persistRecord(ProTransferNetwork.TransferRecord(transferId, active.peer.deviceId,
                sourceName, sourceSize, 0L, "Queued", System.currentTimeMillis(), uri.toString()))
            busy = true; progress = 0; total = 0
            scope.launch {
                try {
                    val hash = withContext(Dispatchers.IO) {
                        network.sendFile(active, uri, transferId) { done, size ->
                            val item = ProTransferNetwork.TransferRecord(transferId, active.peer.deviceId,
                                DocumentFile.fromSingleUri(context, uri)?.name ?: "file", size, done, "Transferring", System.currentTimeMillis(), uri.toString())
                            network.persistRecord(item)
                            main.post { activeRecord = item; progress = done; total = size; status = "Encrypted send: $done / $size bytes" }
                        }
                    }
                    status = "Transfer complete • SHA-256 $hash"
                    network.persistRecord(ProTransferNetwork.TransferRecord(transferId, active.peer.deviceId,
                        sourceName, sourceSize, sourceSize, "Completed", System.currentTimeMillis(), uri.toString()))
                    activeRecord = null
                    transferId = UUID.randomUUID().toString()
                } catch (t: Throwable) {
                    activeRecord?.let { network.persistRecord(it.copy(state = "Paused", updatedAt = System.currentTimeMillis(), sourceUri = uri.toString())) }
                    network.persistRecord(ProTransferNetwork.TransferRecord(transferId, active.peer.deviceId,
                        sourceName, sourceSize, activeRecord?.transferred ?: 0L, "Paused", System.currentTimeMillis(), uri.toString()))
                    status = "Transfer paused/failed: ${t.message ?: "connection lost"}. Same transfer ID ကို ပြန်သုံးပြီး reconnect လုပ်နိုင်ပါတယ်။"
                } finally {
                    busy = false; records = network.history()
                }
            }
        }
    }
    val destinationPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            destination = uri
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            status = "Receive folder selected."
        }
    }

    DisposableEffect(network) {
        onDispose { network.stopDiscovery(); network.stopHosting() }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.WifiTethering, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(8.dp))
                Text("Local Network Transfer", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            }
            Text("Cloud မလိုပါ။ Device နှစ်လုံးလုံး Wi-Fi တစ်ခုတည်းပေါ်ရှိပြီး QR ဖြင့် Trust လုပ်ထားရပါမယ်။", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = {
                    network.startHosting(
                        onAuthenticated = { incoming -> main.post { session = incoming; status = "Trusted device authenticated • ready to receive" } },
                        onError = { error -> main.post { status = error } }
                    )
                    status = "Receiver ဖွင့်ထားသည်။ Nearby discovery စတင်ပါ။"
                }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Wifi, null); Spacer(Modifier.width(5.dp)); Text("Host") }
                OutlinedButton(onClick = {
                    peers = emptyList()
                    network.discover({ peer -> main.post {
                        if (peers.none { it.host == peer.host && it.port == peer.port }) peers = peers + peer
                    } }, { error -> main.post { status = error } })
                    status = "Local network ရှာနေသည်…"
                }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Radar, null); Spacer(Modifier.width(5.dp)); Text("Discover") }
            }
            if (peers.isEmpty()) Text("Nearby devices မတွေ့သေးပါ။ Host ကို အခြားဖုန်းမှာဖွင့်ပြီး Discover လုပ်ပါ။", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            peers.forEach { peer ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(peer.serviceName, fontWeight = FontWeight.SemiBold)
                        Text("${peer.host} • port ${peer.port}", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(enabled = !busy, onClick = {
                        busy = true
                        scope.launch {
                            try {
                                session = withContext(Dispatchers.IO) { network.connect(peer) }
                                status = "Authenticated with trusted device • ready to send"
                            } catch (t: Throwable) {
                                status = "Secure connection rejected: ${t.message}"
                            } finally { busy = false }
                        }
                    }) { Text("Connect") }
                }
            }
            session?.let { active ->
                HorizontalDivider()
                Text("Secure session: ${active.peer.deviceId}", fontWeight = FontWeight.SemiBold)
                if (destination == null) {
                    OutlinedButton(onClick = { destinationPicker.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("Choose receive folder")
                    }
                } else {
                    Text("Receive folder is selected.", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy, onClick = { sourcePicker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Send, null); Spacer(Modifier.width(5.dp)); Text("Send file")
                    }
                    OutlinedButton(enabled = !busy && destination != null, onClick = {
                        val target = destination ?: return@OutlinedButton
                        busy = true; progress = 0; total = 0
                        scope.launch {
                            try {
                                val received = withContext(Dispatchers.IO) {
                                    network.receiveFileToTree(active, target) { done, size ->
                                        val item = network.history().firstOrNull { it.state == "Transferring" && it.bytes == size }
                                        main.post { activeRecord = item; progress = done; total = size; status = "Encrypted receive: $done / $size bytes" }
                                    }
                                }
                                status = "Received ${received.fileName} • ${received.bytes} bytes • SHA-256 verified"
                                activeRecord = null
                                session = null
                            } catch (t: Throwable) {
                                activeRecord?.let { network.persistRecord(it.copy(state = "Paused", updatedAt = System.currentTimeMillis())) }
                                status = "Receive paused/failed: ${t.message ?: "connection lost"}. Partial encrypted transfer ကို staging ထဲမှာ ထိန်းထားပါတယ်။"
                            } finally { busy = false; records = network.history() }
                        }
                    }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.Download, null); Spacer(Modifier.width(5.dp)); Text("Receive") }
                }
                OutlinedButton(onClick = {
                    activeRecord?.let { network.pause(active, it) } ?: runCatching { active.socket.close() }
                    session = null
                    status = "Session closed. Partial receive data is retained for resume."
                }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect / Pause") }
            }
            if (total > 0) {
                LinearProgressIndicator(progress = { (progress.toFloat() / total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                Text("${progress} / ${total} bytes", style = MaterialTheme.typography.labelSmall)
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Transfer history", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { records = network.history() }) { Icon(Icons.Default.Refresh, "Refresh history") }
            }
            if (records.isEmpty()) Text("No transfers yet.", style = MaterialTheme.typography.bodySmall)
            records.take(20).forEach { record ->
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(record.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("${record.state} • ${record.transferred}/${record.bytes} bytes • ${record.peerId}",
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (record.sourceUri != null && record.state in listOf("Paused", "Transferring", "Queued")) {
                        TextButton(enabled = !busy && session?.peer?.deviceId == record.peerId, onClick = {
                            val active = session ?: return@TextButton
                            val uri = Uri.parse(record.sourceUri)
                            busy = true; progress = record.transferred; total = record.bytes; activeRecord = record
                            scope.launch {
                                try {
                                    val hash = withContext(Dispatchers.IO) {
                                        network.sendFile(active, uri, record.id) { done, size ->
                                            val updated = record.copy(bytes = size, transferred = done, state = "Transferring",
                                                updatedAt = System.currentTimeMillis())
                                            network.persistRecord(updated)
                                            main.post { activeRecord = updated; progress = done; total = size }
                                        }
                                    }
                                    network.persistRecord(record.copy(transferred = record.bytes, state = "Completed",
                                        updatedAt = System.currentTimeMillis()))
                                    status = "Resumed transfer complete • SHA-256 $hash"
                                    activeRecord = null
                                } catch (t: Throwable) {
                                    network.persistRecord(record.copy(state = "Paused", updatedAt = System.currentTimeMillis()))
                                    status = "Resume paused/failed: ${t.message ?: "connection lost"}"
                                } finally { busy = false; records = network.history() }
                            }
                        }) { Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(4.dp)); Text("Resume") }
                    }
                }
                HorizontalDivider()
            }
        }
    }
}
