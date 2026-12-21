package com.profilemanager

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import com.google.zxing.BarcodeFormat
import com.google.zxing.MultiFormatWriter
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.UUID

data class TrustedTransferDevice(val id:String,val name:String,val publicKey:String,val fingerprint:String,val addedAt:Long)

object TransferIdentityStore {
    private const val PREFS="pro_transfer_identity"
    private const val ALIAS="pro_file_manager_identity_v1"
    private fun prefs(context:Context)=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
    private fun keyStore():KeyStore=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
    @Synchronized
    private fun ensureKey() {
        val store=keyStore()
        if(store.containsAlias(ALIAS)) return
        val generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore")
        generator.initialize(KeyGenParameterSpec.Builder(ALIAS,KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256).setUserAuthenticationRequired(false).build())
        generator.generateKeyPair()
    }
    private fun publicKeyBytes():ByteArray { ensureKey(); return keyStore().getCertificate(ALIAS).publicKey.encoded }
    fun publicKeyEncoded():ByteArray = publicKeyBytes().copyOf()
    fun deviceName(context:Context):String=prefs(context).getString("device_name",android.os.Build.MODEL?.takeIf{it.isNotBlank()}?: "Android device") ?: "Android device"
    fun setDeviceName(context:Context,name:String) { prefs(context).edit().putString("device_name",name.trim().take(32)).apply() }
    fun deviceId(context:Context):String= fingerprint(context).take(12)
    fun fingerprint(context:Context):String=MessageDigest.getInstance("SHA-256").digest(publicKeyBytes()).joinToString(""){"%02X".format(it)}
    fun pairingPayload(context:Context):String {
        val key=Base64.encodeToString(publicKeyBytes(),Base64.NO_WRAP)
        val body=JSONObject().put("protocol","pro-transfer").put("version",1)
            .put("deviceId",deviceId(context)).put("name",deviceName(context))
            .put("publicKey",key).put("fingerprint",fingerprint(context))
            .put("nonce",UUID.randomUUID().toString()).toString()
        return "PROTRANSFER:"+Base64.encodeToString(body.toByteArray(Charsets.UTF_8),Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }
    fun parsePairingPayload(raw:String):TrustedTransferDevice {
        require(raw.startsWith("PROTRANSFER:")){"Not a Pro Transfer pairing code"}
        val decoded=String(Base64.decode(raw.removePrefix("PROTRANSFER:"),Base64.URL_SAFE or Base64.NO_WRAP),Charsets.UTF_8)
        val json=JSONObject(decoded)
        require(json.optString("protocol")=="pro-transfer" && json.optInt("version")==1){"Unsupported pairing protocol"}
        val key=json.getString("publicKey")
        val keyBytes=Base64.decode(key,Base64.NO_WRAP)
        val actual=MessageDigest.getInstance("SHA-256").digest(keyBytes).joinToString(""){"%02X".format(it)}
        require(actual==json.getString("fingerprint")){"Public-key fingerprint mismatch"}
        // deviceId is derived from the fingerprint; a payload claiming a
        // different one is forged/confused and must not be trusted.
        require(json.getString("deviceId")==actual.take(12)){"Device ID does not match fingerprint"}
        // The key must actually decode as an EC public key, not just hash
        // to the claimed fingerprint.
        val decodedKey=runCatching{java.security.KeyFactory.getInstance("EC")
            .generatePublic(java.security.spec.X509EncodedKeySpec(keyBytes))}.getOrNull()
        require(decodedKey!=null && decodedKey.algorithm=="EC"){"Invalid EC public key"}
        return TrustedTransferDevice(json.getString("deviceId"),json.getString("name").take(32),key,actual,System.currentTimeMillis())
    }
    fun trusted(context:Context):List<TrustedTransferDevice> {
        val raw=prefs(context).getString("trusted_devices","[]") ?: "[]"
        return runCatching {
            val arr=JSONArray(raw)
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { TrustedTransferDevice(it.getString("id"),it.getString("name"),it.getString("publicKey"),it.getString("fingerprint"),it.getLong("addedAt")) } }
        }.getOrDefault(emptyList())
    }
    fun trust(context:Context,device:TrustedTransferDevice) {
        val all=trusted(context).filterNot{it.fingerprint==device.fingerprint}+device
        val arr=JSONArray()
        all.forEach{arr.put(JSONObject().put("id",it.id).put("name",it.name).put("publicKey",it.publicKey).put("fingerprint",it.fingerprint).put("addedAt",it.addedAt))}
        check(prefs(context).edit().putString("trusted_devices",arr.toString()).commit()){"Could not save trusted device"}
    }
    fun revoke(context:Context,fingerprint:String) {
        val arr=JSONArray()
        trusted(context).filterNot{it.fingerprint==fingerprint}.forEach{arr.put(JSONObject().put("id",it.id).put("name",it.name).put("publicKey",it.publicKey).put("fingerprint",it.fingerprint).put("addedAt",it.addedAt))}
        prefs(context).edit().putString("trusted_devices",arr.toString()).apply()
    }
    fun signChallenge(challenge:ByteArray):ByteArray {
        ensureKey()
        val key=keyStore().getKey(ALIAS,null) as java.security.PrivateKey
        return Signature.getInstance("SHA256withECDSA").run{initSign(key);update(challenge);sign()}
    }
}

private fun makePairingQr(payload:String,size:Int=720):Bitmap?=runCatching {
    val matrix=MultiFormatWriter().encode(payload,BarcodeFormat.QR_CODE,size,size)
    Bitmap.createBitmap(size,size,Bitmap.Config.ARGB_8888).also { bmp ->
        for(y in 0 until size) for(x in 0 until size) bmp.setPixel(x,y,if(matrix[x,y]) AndroidColor.BLACK else AndroidColor.WHITE)
    }
}.getOrNull()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProTransferCenter(modifier:Modifier=Modifier) {
    val context= LocalContext.current
    var deviceName by remember { mutableStateOf(TransferIdentityStore.deviceName(context)) }
    var nameDraft by remember { mutableStateOf(deviceName) }
    var fingerprint by remember { mutableStateOf("") }
    var qrPayload by remember { mutableStateOf("") }
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var devices by remember { mutableStateOf(TransferIdentityStore.trusted(context)) }
    var selectedTab by remember { mutableStateOf("Transfer") }
    var scanned by remember { mutableStateOf<TrustedTransferDevice?>(null) }
    var error by remember { mutableStateOf("") }
    var showQr by remember { mutableStateOf(false) }
    val scanner= rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val contents=result.data?.getStringExtra("SCAN_RESULT")
        if(result.resultCode==android.app.Activity.RESULT_OK && !contents.isNullOrBlank()) {
            runCatching { TransferIdentityStore.parsePairingPayload(contents) }
                .onSuccess { scanned=it; error="" }.onFailure { error=it.message ?: "Invalid pairing code" }
        }
    }
    LaunchedEffect(Unit) {
        runCatching { fingerprint=TransferIdentityStore.fingerprint(context) }
            .onFailure { error="Secure identity initialization failed: "+(it.message ?: "unknown error") }
    }
    Column(modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(20.dp)) {
            Row(Modifier.fillMaxWidth().padding(6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Transfer" to Icons.Default.SwapHoriz, "My Device" to Icons.Default.Smartphone, "Pair Device" to Icons.Default.QrCode2).forEach { (tab, icon) ->
                    val selected = selectedTab == tab
                    Surface(onClick = { selectedTab = tab }, modifier = Modifier.weight(1f).animateContentSize(tween(180)),
                        shape = RoundedCornerShape(15.dp),
                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(vertical = 11.dp, horizontal = 3.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(icon, null, tint = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(tab, style = MaterialTheme.typography.labelMedium, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
        AnimatedContent(targetState = selectedTab, modifier = Modifier.weight(1f).fillMaxWidth(), transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) }, label = "pro-transfer-section") { tab ->
            LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                when (tab) {
                    "My Device" -> item {
                        Card(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Default.WifiTethering, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(30.dp))
                                    Spacer(Modifier.width(10.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("Pro Transfer", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                                        Text("Offline device-to-device transfer", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    AssistChip(onClick = {}, label = { Text("Local only") }, leadingIcon = { Icon(Icons.Default.WifiOff, null) })
                                }
                                Text("Device identity", style = MaterialTheme.typography.titleMedium)
                                OutlinedTextField(value = nameDraft, onValueChange = { nameDraft = it.take(32) }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Device name") }, supportingText = { Text("This name is shown to nearby Pro File Manager users.") })
                                Button(onClick = {
                                    val clean = nameDraft.trim()
                                    if (clean.length < 2) error = "Device name must contain at least 2 characters."
                                    else { TransferIdentityStore.setDeviceName(context, clean); deviceName = clean; error = "Device name saved." }
                                }, modifier = Modifier.fillMaxWidth()) { Icon(Icons.Default.Save, null); Spacer(Modifier.width(8.dp)); Text("Save device name") }
                                HorizontalDivider()
                                Text("Unique device ID", style = MaterialTheme.typography.labelLarge)
                                Text(runCatching { TransferIdentityStore.deviceId(context) }.getOrDefault("Unavailable"), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Identity fingerprint", style = MaterialTheme.typography.labelLarge)
                                Text(if (fingerprint.isBlank()) "Creating secure identity…" else fingerprint.chunked(4).joinToString(" "), style = MaterialTheme.typography.bodySmall)
                                Text("Private key is stored in Android Keystore and is not included in the QR code.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                    "Pair Device" -> {
                        item {
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Pair a trusted device", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                    Text("Show your QR code on one phone, then scan it from the other phone. Always compare the fingerprint shown on both devices before trusting.", style = MaterialTheme.typography.bodySmall)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Button(onClick = {
                                            runCatching {
                                                qrPayload = TransferIdentityStore.pairingPayload(context)
                                                qrBitmap = makePairingQr(qrPayload)
                                                check(qrBitmap != null) { "Could not generate QR" }
                                                showQr = true
                                            }.onFailure { error = it.message ?: "QR generation failed" }
                                        }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.QrCode2, null); Spacer(Modifier.width(6.dp)); Text("Show my QR") }
                                        OutlinedButton(onClick = {
                                            val integrator = com.journeyapps.barcodescanner.ScanOptions().apply {
                                                setDesiredBarcodeFormats(com.journeyapps.barcodescanner.ScanOptions.QR_CODE)
                                                setPrompt("Scan another Pro File Manager device")
                                                setBeepEnabled(false)
                                                setOrientationLocked(false)
                                            }
                                            scanner.launch(integrator.createScanIntent(context))
                                        }, modifier = Modifier.weight(1f)) { Icon(Icons.Default.QrCodeScanner, null); Spacer(Modifier.width(6.dp)); Text("Scan QR") }
                                    }
                                    if (showQr && qrBitmap != null) {
                                        Image(qrBitmap!!.asImageBitmap(), contentDescription = "Pro Transfer pairing QR", modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp))
                                        Text("Device: $deviceName • ID: ${runCatching { TransferIdentityStore.deviceId(context) }.getOrDefault("Unavailable")}", style = MaterialTheme.typography.labelSmall)
                                    }
                                    if (error.isNotBlank()) Text(error, color = if (error.contains("saved")) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                        item {
                            Text("Trusted devices (${devices.size})", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            if (devices.isEmpty()) Text("No trusted devices yet. Pair another phone by QR code.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        items(devices, key = { it.fingerprint }) { device ->
                            Card(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.VerifiedUser, null, tint = MaterialTheme.colorScheme.primary)
                                        Spacer(Modifier.width(8.dp))
                                        Column(Modifier.weight(1f)) {
                                            Text(device.name, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold)
                                            Text("ID ${device.id}", style = MaterialTheme.typography.labelSmall)
                                        }
                                        TextButton(onClick = { TransferIdentityStore.revoke(context, device.fingerprint); devices = TransferIdentityStore.trusted(context) }) { Text("Revoke", color = MaterialTheme.colorScheme.error) }
                                    }
                                    Text(device.fingerprint.chunked(4).joinToString(" "), style = MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                    "Transfer" -> item { ProTransferNetworkPanel() }
                }
            }
        }
    }
    scanned?.let { peer ->
        AlertDialog(onDismissRequest={scanned=null},title={Text("Trust this device?")},text={
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)) {
                Text(peer.name,style=MaterialTheme.typography.titleMedium)
                Text("Device ID: ${peer.id}")
                Text("Fingerprint:")
                Text(peer.fingerprint.chunked(4).joinToString(" "),style=MaterialTheme.typography.bodySmall)
                Text("Only trust this device if the fingerprint matches the other phone's screen.",color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            }
        },confirmButton={TextButton(onClick={
            runCatching{TransferIdentityStore.trust(context,peer)}
                .onSuccess{devices=TransferIdentityStore.trusted(context);scanned=null;error="Trusted device saved."}
                .onFailure{error=it.message ?: "Could not save trusted device";scanned=null}
        }){Text("Trust device")}},dismissButton={TextButton(onClick={scanned=null}){Text("Cancel")}})
    }
}

