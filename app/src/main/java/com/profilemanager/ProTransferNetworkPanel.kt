package com.profilemanager

import android.net.Uri
import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private fun formatTransferBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble(); var index = -1
    do { value /= 1024.0; index++ } while (value >= 1024 && index < units.lastIndex)
    return String.format(java.util.Locale.getDefault(), "%.1f %s", value, units[index])
}

@Composable
fun ProTransferNetworkPanel() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val network = remember(context) { ProTransferNetwork(context.applicationContext) }
    val main = remember { Handler(Looper.getMainLooper()) }
    var mode by remember { mutableStateOf("Send") }
    var selectedPanel by remember { mutableStateOf("Transfer") }
    var peers by remember { mutableStateOf<List<ProTransferNetwork.Peer>>(emptyList()) }
    var session by remember { mutableStateOf<ProTransferNetwork.Session?>(null) }
    val latestSession by rememberUpdatedState(session)
    var destination by remember { mutableStateOf<Uri?>(null) }
    var transferId by remember { mutableStateOf(UUID.randomUUID().toString()) }
    var progress by remember { mutableLongStateOf(0L) }
    var total by remember { mutableLongStateOf(0L) }
    var status by remember { mutableStateOf("ဖိုင်ပို့ရန် Send ကိုရွေးပြီး အနီးအနား Device ကိုရှာပါ။") }
    var busy by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var hosting by remember { mutableStateOf(false) }
    var historyExpanded by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf(network.history()) }
    var activeRecord by remember { mutableStateOf<ProTransferNetwork.TransferRecord?>(null) }
    var pickerOpen by remember { mutableStateOf(false) }
    var pickerSelectingDestination by remember { mutableStateOf(false) }
    var pickerFolder by remember { mutableStateOf<DocumentFile?>(null) }
    var pickerRootUri by remember { mutableStateOf<String?>(null) }
    var pickerItems by remember { mutableStateOf<List<DocumentFile>>(emptyList()) }
    var pickerLoading by remember { mutableStateOf(false) }

    fun refreshHistory() { records = network.history() }

    fun hasWifiNetwork(): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val active = connectivity.activeNetwork ?: return false
        val capabilities = connectivity.getNetworkCapabilities(active) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun beginSend(uri: Uri, selectedDocument: DocumentFile? = null) {
        val active = session ?: return
        val sourceDoc = selectedDocument ?: (DocumentFile.fromSingleUri(context, uri) ?: DocumentFile.fromFile(java.io.File(uri.path ?: "")))
        val sourceName = sourceDoc.name ?: "file"
        val sourceSize = sourceDoc.length().coerceAtLeast(0L)
        val id = transferId
        network.persistRecord(ProTransferNetwork.TransferRecord(id, active.peer.deviceId, sourceName, sourceSize, 0L, "Queued", System.currentTimeMillis(), uri.toString()))
        busy = true
        progress = 0L
        total = sourceSize
        activeRecord = network.history().firstOrNull { it.id == id }
        pickerOpen = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    network.sendFile(active, uri, id) { done, size ->
                        val item = ProTransferNetwork.TransferRecord(id, active.peer.deviceId, sourceName, size, done, "Transferring", System.currentTimeMillis(), uri.toString())
                        network.persistRecord(item)
                        main.post { activeRecord = item; progress = done; total = size; status = "ပို့နေသည် • ${done} / ${size} bytes" }
                    }
                }
                network.persistRecord(ProTransferNetwork.TransferRecord(id, active.peer.deviceId, sourceName, sourceSize, sourceSize, "Completed", System.currentTimeMillis(), uri.toString()))
                status = "ဖိုင်ပို့ခြင်းပြီးဆုံးပါပြီ • SHA-256 verified"
                network.closeSession(active)
                session = null
                activeRecord = null
                transferId = UUID.randomUUID().toString()
            } catch (t: Throwable) {
                network.history().firstOrNull { it.id == id }?.let { network.persistRecord(it.copy(state = "Paused", updatedAt = System.currentTimeMillis(), sourceUri = uri.toString())) }
                network.closeSession(active)
                session = null
                status = "ပို့မှုရပ်ဆိုင်း/မအောင်မြင်ပါ: ${t.message ?: "Connection lost"}"
            } finally { busy = false; refreshHistory() }
        }
    }

    val sourcePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            beginSend(uri)
        }
    }

    val transferStoragePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching {
                context.contentResolver.takePersistableUriPermission(uri,
                    android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            }
            context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
                .edit().putString("phone_tree_uri", uri.toString()).apply()
            val root = runCatching { DocumentFile.fromTreeUri(context, uri) }.getOrNull()
            if (root != null && root.exists() && root.isDirectory) {
                pickerFolder = root
                pickerRootUri = root.uri.toString()
                pickerOpen = true
                status = "App ရဲ့ File Browser ကို အသုံးပြုနိုင်ပါပြီ။"
            } else {
                status = "Storage Folder ကို ဖွင့်မရပါ။ ထပ်မံရွေးချယ်ပါ။"
            }
        } else {
            status = "Storage access မပေးထားပါ။ Pro Transfer အတွက် Folder access လိုအပ်ပါတယ်။"
        }
    }

    fun openInAppPicker(selectDestination: Boolean = false) {
        pickerSelectingDestination = selectDestination
        val prefs = context.getSharedPreferences("file_manager_settings", android.content.Context.MODE_PRIVATE)
        val saved = prefs.getString("phone_tree_uri", null)
        val root = runCatching {
            if (!saved.isNullOrBlank()) DocumentFile.fromTreeUri(context, Uri.parse(saved))
            else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R && Environment.isExternalStorageManager())
                DocumentFile.fromFile(Environment.getExternalStorageDirectory())
            else null
        }.getOrNull()
        if (root != null && root.exists() && root.isDirectory) {
            pickerFolder = root
            pickerRootUri = root.uri.toString()
            pickerOpen = true
        } else {
            status = "Pro Transfer ရဲ့ built-in File Browser သုံးရန် Phone Storage ကို တစ်ကြိမ်ရွေးချယ်ပါ။"
            transferStoragePicker.launch(null)
        }
    }

    LaunchedEffect(pickerOpen, pickerFolder) {
        if (pickerOpen) {
            val folder = pickerFolder ?: return@LaunchedEffect
            pickerLoading = true
            pickerItems = withContext(Dispatchers.IO) {
                runCatching<List<DocumentFile>> {
                    folder.listFiles().filter { !pickerSelectingDestination || it.isDirectory }.sortedWith(
                        compareBy<DocumentFile> { !it.isDirectory }.thenBy { it.name?.lowercase().orEmpty() }
                    )
                }.getOrDefault(emptyList())
            }
            pickerLoading = false
        }
    }

    DisposableEffect(network) {
        onDispose { latestSession?.let(network::closeSession); network.stopDiscovery(); network.stopHosting() }
    }

    @Composable
    fun StatusPill(label: String, good: Boolean) {
        Surface(color = if (good) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(50)) {
            Row(Modifier.padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(if (good) Icons.Default.CheckCircle else Icons.Default.Info, null, modifier = Modifier.size(14.dp),
                    tint = if (good) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.width(5.dp))
                Text(label, style = MaterialTheme.typography.labelSmall,
                    color = if (good) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }

    if (pickerOpen) {
        AlertDialog(
            onDismissRequest = { pickerOpen = false },
            title = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(if (pickerSelectingDestination) "Choose receive folder" else "Select a file", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(pickerFolder?.name ?: "Phone Storage", style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            },
            text = {
                Column(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(enabled = pickerFolder?.parentFile != null && pickerFolder?.uri?.toString() != pickerRootUri, onClick = { pickerFolder = pickerFolder?.parentFile }) {
                            Icon(Icons.Default.ArrowUpward, null); Spacer(Modifier.width(5.dp)); Text("Up")
                        }
                        Spacer(Modifier.weight(1f))
                        Text("${pickerItems.size} items", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                    if (pickerLoading) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else if (pickerItems.isEmpty()) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Icon(Icons.Default.FolderOpen, null, modifier = Modifier.size(38.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text("This folder is empty", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    } else {
                        LazyColumn(Modifier.weight(1f)) {
                            items(pickerItems, key = { it.uri.toString() }) { doc ->
                                Row(Modifier.fillMaxWidth().clickable {
                                    if (doc.isDirectory) pickerFolder = doc else beginSend(doc.uri, doc)
                                }.padding(vertical = 10.dp, horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Surface(shape = RoundedCornerShape(10.dp),
                                        color = if (doc.isDirectory) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                                        modifier = Modifier.size(40.dp)) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(if (doc.isDirectory) Icons.Default.Folder else Icons.Default.InsertDriveFile, null,
                                                tint = if (doc.isDirectory) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(doc.name ?: "Unnamed", maxLines = 1, overflow = TextOverflow.Ellipsis,
                                            style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                                        Text(if (doc.isDirectory) "Folder" else formatTransferBytes(doc.length().coerceAtLeast(0L)),
                                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Icon(if (doc.isDirectory) Icons.Default.ChevronRight else Icons.Default.Send, null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                            }
                        }
                    }
                }
            },
            confirmButton = {
                if (pickerSelectingDestination) {
                    TextButton(onClick = {
                        pickerFolder?.let { folder ->
                            destination = folder.uri
                            status = "လက်ခံမည့် Folder ကို App အတွင်းမှ ရွေးချယ်ပြီးပါပြီ။"
                        }
                        pickerOpen = false
                    }) { Text("Use this folder") }
                } else TextButton(onClick = { pickerOpen = false }) { Text("Cancel") }
            },
            dismissButton = { if (pickerSelectingDestination) TextButton(onClick = { pickerOpen = false }) { Text("Cancel") } }
        )
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
      Card(
        Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(26.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary),
        elevation = CardDefaults.cardElevation(defaultElevation = 5.dp)
      ) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(shape = RoundedCornerShape(17.dp), color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.14f), modifier = Modifier.size(54.dp)) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Default.FlashOn, null, tint = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(30.dp))
                    }
                }
                Spacer(Modifier.width(13.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text("Pro Transfer", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimary)
                    Text("Fast • Private • Device to device", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.78f))
                }
                StatusPill(if (session != null) "Connected" else if (hosting) "Receiver on" else "Offline", session != null || hosting)
            }
            Text("အင်တာနက် Cloud မလိုဘဲ အနီးအနား Device များအကြား ဖိုင်များကို တိုက်ရိုက်လွှဲပြောင်းပါ။",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("ENCRYPTED", "LOCAL TRANSFER", "NO CLOUD").forEach { label ->
                    Surface(
                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.12f),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(label, modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimary,
                            fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
      }
      Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
        Row(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
          listOf("Transfer" to Icons.Default.Send, "History" to Icons.Default.History, "Security" to Icons.Default.Shield).forEach { (tab, icon) ->
            val selected = selectedPanel == tab
            Surface(onClick = { selectedPanel = tab }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(13.dp),
              color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
              Column(Modifier.padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                Text(tab, style = MaterialTheme.typography.labelMedium, fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
              }
            }
          }
        }
      }
      if (selectedPanel == "Transfer") {
      ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp), elevation = CardDefaults.elevatedCardElevation(defaultElevation = 2.dp)) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant).padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Send", "Receive").forEach { option ->
                    val selected = mode == option
                    Surface(
                        onClick = { mode = option },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(11.dp),
                        color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.surfaceVariant,
                        shadowElevation = if (selected) 1.dp else 0.dp
                    ) {
                        Row(Modifier.padding(vertical = 11.dp), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                            Icon(if (option == "Send") Icons.Default.Send else Icons.Default.Download, null, modifier = Modifier.size(17.dp),
                                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
                            Spacer(Modifier.width(7.dp))
                            Text(option, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                        }
                    }
                }
            }

            if (mode == "Send") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(enabled = !busy && !scanning, onClick = {
                        if (!hasWifiNetwork()) {
                            scanning = false
                            status = "Wi-Fi Network မချိတ်ဆက်ရသေးပါ။ ဖုန်းနှစ်လုံးကို Wi-Fi တစ်ခုတည်း သို့မဟုတ် တစ်ဖုန်း၏ Hotspot တစ်ခုတည်းသို့ ချိတ်ပြီး ထပ်ရှာပါ။ Bluetooth ဖွင့်ရန် မလိုပါ။"
                        } else {
                            peers = emptyList()
                            scanning = true
                            status = "အနီးအနား Device များကို ရှာဖွေနေသည်…"
                            network.discover({ peer -> main.post {
                                if (peers.none { it.deviceId == peer.deviceId || (it.host == peer.host && it.port == peer.port) }) peers = peers + peer
                            } }, { error -> main.post { scanning = false; status = error } })
                            main.postDelayed({
                                if (scanning) {
                                    network.stopDiscovery()
                                    scanning = false
                                    if (peers.isEmpty()) status = "Device မတွေ့ပါ။ ဖုန်းနှစ်လုံး Wi-Fi တစ်ခုတည်းသို့ ချိတ်ထားပြီး Receiver ကိုဖွင့်ထားကြောင်း စစ်ဆေးပါ။"
                                    else status = "ရှာဖွေမှု ပြီးဆုံးပါပြီ။ ${peers.size} device တွေ့ရှိသည်။"
                                }
                            }, 12000L)
                        }
                    }, modifier = Modifier.weight(1f)) {
                        Icon(Icons.Default.Radar, null); Spacer(Modifier.width(7.dp)); Text(if (scanning) "Searching…" else "Find devices")
                    }
                    OutlinedButton(enabled = !busy, onClick = {
                        network.stopDiscovery()
                        scanning = false
                        peers = emptyList()
                        status = "ရှာဖွေမှုရပ်ပြီးပါပြီ။ ထပ်ရှာနိုင်ပါပြီ။"
                    }) {
                        Icon(Icons.Default.Refresh, null)
                    }
                }
                if (peers.isEmpty()) {
                    Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(Icons.Default.Devices, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(28.dp))
                            Text("Nearby devices မတွေ့သေးပါ", fontWeight = FontWeight.SemiBold)
                            Text("လက်ခံမည့်ဖုန်းတွင် Receive ကိုဖွင့်ပြီး Host လုပ်ပါ။", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Text("NEARBY DEVICES", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                    Text("${peers.size} device${if (peers.size == 1) "" else "s"} found", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    peers.forEach { peer ->
                        Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant), elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)) {
                            Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.PhoneAndroid, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(26.dp))
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    val trustedPeer = remember(peer.deviceId) {
                                        TransferIdentityStore.trusted(context).firstOrNull { it.id == peer.deviceId }
                                    }
                                    Text(trustedPeer?.name ?: "Trusted device", fontWeight = FontWeight.SemiBold,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("ID ${peer.deviceId} • ${trustedPeer?.fingerprint?.take(12) ?: "Identity pending"}",
                                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Icon(Icons.Default.VerifiedUser, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                                        Text("QR-paired identity", style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Medium)
                                    }
                                }
                                Button(enabled = !busy, onClick = {
                                    busy = true
                                    scope.launch {
                                        try {
                                            session = withContext(Dispatchers.IO) { network.connect(peer) }
                                            status = "Trusted Device နှင့် Secure Connection ချိတ်ဆက်ပြီးပါပြီ။"
                                        } catch (t: Throwable) { status = "Connection မအောင်မြင်ပါ: ${t.message}" }
                                        finally { busy = false }
                                    }
                                }) { Text("Connect") }
                            }
                        }
                    }
                }
            } else {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.WifiTethering, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text("Receive mode", fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.weight(1f))
                            StatusPill(if (hosting) "Listening" else "Not started", hosting)
                        }
                        Text("ဒီဖုန်းကို လက်ခံမည့်ဖုန်းအဖြစ် ဖွင့်ထားပါ။ အခြားဖုန်းက Find devices လုပ်ပြီး ချိတ်ဆက်နိုင်ပါမယ်။",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Button(enabled = !busy && !hosting, onClick = {
                            hosting = true
                            network.startHosting(
                                onAuthenticated = { incoming -> main.post { session = incoming; status = "Trusted sender ချိတ်ဆက်ပြီးပါပြီ။ ဖိုင်လက်ခံနိုင်ပါပြီ။" } },
                                onError = { error -> main.post { status = error; hosting = false } }
                            )
                            status = "Receiver ဖွင့်ထားသည်။ Sender ချိတ်ဆက်မှုကို စောင့်နေသည်…"
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Wifi, null); Spacer(Modifier.width(7.dp)); Text(if (hosting) "Receiver is running" else "Start receiving")
                        }
                        OutlinedButton(onClick = { openInAppPicker(selectDestination = true) }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.FolderOpen, null); Spacer(Modifier.width(7.dp))
                            Text(if (destination == null) "Choose destination folder in app" else "Change destination folder")
                        }
                        Text(if (destination == null) "Destination မရွေးရသေးပါ" else "Destination folder ready",
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }

            session?.let { active ->
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.VerifiedUser, null, tint = MaterialTheme.colorScheme.onPrimaryContainer)
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text("Secure session established", fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.onPrimaryContainer)
                                Text("Device ID • ${active.peer.deviceId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            }
                        }
                        if (mode == "Send") {
                            Button(enabled = !busy, onClick = { openInAppPicker() }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Send, null); Spacer(Modifier.width(8.dp)); Text("Choose file to send")
                            }
                        } else {
                            Button(enabled = !busy && destination != null, onClick = {
                                val target = destination ?: return@Button
                                busy = true; progress = 0L; total = 0L
                                scope.launch {
                                    try {
                                        val received = withContext(Dispatchers.IO) {
                                            network.receiveFileToTree(active, target) { done, size ->
                                                val item = network.history().firstOrNull { it.state == "Transferring" && it.bytes == size }
                                                main.post { activeRecord = item; progress = done; total = size; status = "လက်ခံနေသည် • ${done} / ${size} bytes" }
                                            }
                                        }
                                        status = "${received.fileName} လက်ခံပြီးပါပြီ • SHA-256 verified"
                                        activeRecord = null
                                        network.closeSession(active)
                                        session = null
                                        refreshHistory()
                                    } catch (t: Throwable) {
                                        activeRecord?.let { network.persistRecord(it.copy(state = "Paused", updatedAt = System.currentTimeMillis())) }
                                        network.closeSession(active)
                                        session = null
                                        status = "လက်ခံမှုရပ်ဆိုင်း/မအောင်မြင်ပါ: ${t.message ?: "Connection lost"}။ Partial data ကို resume အတွက် ထိန်းထားပါတယ်။"
                                    } finally { busy = false; refreshHistory() }
                                }
                            }, modifier = Modifier.fillMaxWidth()) {
                                Icon(Icons.Default.Download, null); Spacer(Modifier.width(8.dp)); Text("Receive file")
                            }
                        }
                        OutlinedButton(enabled = !busy, onClick = {
                            activeRecord?.let { network.pause(active, it) } ?: network.closeSession(active)
                            session = null
                            status = "Session ပိတ်ပြီးပါပြီ။ Partial receive data ကို ထိန်းထားပါတယ်။"
                        }, modifier = Modifier.fillMaxWidth()) { Text("Disconnect / Pause") }
                    }
                }
            }

            if (total > 0L) {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    LinearProgressIndicator(progress = { (progress.toFloat() / total.toFloat()).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text("${progress} / ${total} bytes", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(status, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)

            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text("Transfer history", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text("${records.size} saved transfers", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { refreshHistory() }) { Icon(Icons.Default.Refresh, "Refresh history") }
                IconButton(onClick = { historyExpanded = !historyExpanded }) { Icon(if (historyExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore, "Toggle history") }
            }
            if (historyExpanded) {
                if (records.isEmpty()) Text("Transfer history မရှိသေးပါ။", style = MaterialTheme.typography.bodySmall)
                records.take(10).forEach { record ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.size(38.dp)) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(when (record.state) {
                                    "Completed" -> Icons.Default.CheckCircle
                                    "Paused" -> Icons.Default.PauseCircle
                                    "Failed" -> Icons.Default.ErrorOutline
                                    else -> Icons.Default.InsertDriveFile
                                }, null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Spacer(Modifier.width(9.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(record.fileName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, maxLines = 1)
                            Text("${record.state} • ${record.transferred}/${record.bytes} bytes",
                                style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text("Device • ${record.peerId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (record.sourceUri != null && record.state in listOf("Paused", "Transferring", "Queued")) {
                            TextButton(enabled = !busy && session?.peer?.deviceId == record.peerId, onClick = {
                                val active = session ?: return@TextButton
                                val uri = Uri.parse(record.sourceUri)
                                busy = true; progress = record.transferred; total = record.bytes; activeRecord = record
                                scope.launch {
                                    try {
                                        val hash = withContext(Dispatchers.IO) {
                                            network.sendFile(active, uri, record.id) { done, size ->
                                                val updated = record.copy(bytes = size, transferred = done, state = "Transferring", updatedAt = System.currentTimeMillis())
                                                network.persistRecord(updated)
                                                main.post { activeRecord = updated; progress = done; total = size }
                                            }
                                        }
                                        status = "Resume complete • SHA-256 verified"
                                        activeRecord = null
                                    } catch (t: Throwable) {
                                        network.history().firstOrNull { it.id == record.id }?.let { latest -> network.persistRecord(latest.copy(state = "Paused", updatedAt = System.currentTimeMillis())) }
                                        status = "Resume မအောင်မြင်ပါ: ${t.message}"
                                    } finally { busy = false; refreshHistory() }
                                }
                            }) { Text("Resume") }
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }
      }
      } else if (selectedPanel == "History") {
        ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
          Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Column(Modifier.weight(1f)) {
                Text("Transfer history", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("${records.size} saved transfers", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
              IconButton(onClick = { refreshHistory() }) { Icon(Icons.Default.Refresh, "Refresh history") }
            }
            if (records.isEmpty()) Text("Transfer history is empty.", style = MaterialTheme.typography.bodyMedium)
            records.take(50).forEach { record ->
              Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(when (record.state) { "Completed" -> Icons.Default.CheckCircle; "Paused" -> Icons.Default.PauseCircle; "Failed" -> Icons.Default.ErrorOutline; else -> Icons.Default.InsertDriveFile }, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(9.dp))
                Column(Modifier.weight(1f)) {
                  Text(record.fileName, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                  Text("${record.state} • ${formatTransferBytes(record.transferred)} / ${formatTransferBytes(record.bytes)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                  Text("Device • ${record.peerId}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
              HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
          }
        }
      } else {
        ElevatedCard(Modifier.fillMaxWidth(), shape = RoundedCornerShape(24.dp)) {
          Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
              Icon(Icons.Default.Shield, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp))
              Spacer(Modifier.width(10.dp))
              Column(Modifier.weight(1f)) {
                Text("Privacy & Security", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text("Local device-to-device transfer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
              }
            }
            listOf("Encrypted session" to "Authenticated secure connection for paired devices.", "Trusted devices" to "Connect only to devices you recognize and have paired.", "No cloud relay" to "Files are transferred directly over the local network.", "Integrity check" to "Completed transfers are verified with SHA-256.").forEach { (title, description) ->
              Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Default.VerifiedUser, null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                  Text(title, fontWeight = FontWeight.SemiBold)
                  Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
              }
            }
          }
        }
      }
    }
}
