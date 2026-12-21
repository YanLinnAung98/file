package com.profilemanager

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Base64
import android.os.StatFs
import android.net.Uri
import android.net.wifi.WifiManager
import androidx.documentfile.provider.DocumentFile
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.PublicKey
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKey
import org.json.JSONObject

/**
 * Same-LAN Pro Transfer transport. Discovery uses Android NSD; the TCP protocol
 * authenticates both peers before deriving a session key or accepting file data.
 * This class deliberately has no cloud/server dependency.
 */
class ProTransferNetwork(private val context: Context) {
    data class Peer(val serviceName: String, val host: String, val port: Int, val deviceId: String)
    data class Session(val socket: Socket, val key: SecretKey, val peer: Peer)
    data class TransferRecord(
        val id: String, val peerId: String, val fileName: String, val bytes: Long,
        val transferred: Long, val state: String, val updatedAt: Long, val sourceUri: String? = null
    )

    companion object {
        const val SERVICE_TYPE = "_protransfer._tcp."
        const val CHUNK_SIZE = 256 * 1024
        private const val MAX_FRAME = 1024 * 1024
        private const val PREFS = "pro_transfer_history"
    }

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val sockets = ConcurrentHashMap<String, Socket>()
    @Volatile private var multicastLock: WifiManager.MulticastLock? = null

    private fun acquireMulticastLock() {
        runCatching {
            val wifi = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            val lock = multicastLock ?: wifi.createMulticastLock("ProFileManager:ProTransfer-mDNS").apply {
                setReferenceCounted(false)
                multicastLock = this
            }
            if (!lock.isHeld) lock.acquire()
        }
    }

    private fun releaseMulticastLockIfIdle() {
        if (discoveryListener == null && (server == null || server?.isClosed != false)) {
            multicastLock?.let { lock -> if (lock.isHeld) runCatching { lock.release() } }
        }
    }

    fun closeSession(session: Session) {
        runCatching { session.socket.close() }
        sockets.entries.removeAll { it.value === session.socket }
    }
    @Volatile private var discoveryListener: NsdManager.DiscoveryListener? = null
    // Generation token: callbacks from a superseded/stopped scan are ignored
    // so a late onError/onPeer can never leak into (or kill) a newer scan.
    @Volatile private var discoveryGeneration = 0
    @Volatile private var registrationListener: NsdManager.RegistrationListener? = null
    @Volatile private var server: ServerSocket? = null

    fun discover(onPeer: (Peer) -> Unit, onError: (String) -> Unit = {}) {
        stopDiscovery()
        acquireMulticastLock()
        val generation = ++discoveryGeneration
        fun current() = generation == discoveryGeneration
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                if (!current()) return
                if (info.serviceType.trimEnd('.') != SERVICE_TYPE.trimEnd('.')) return
                nsd.resolveService(info, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        if (!current()) return
                        // An error must not leak a running discovery behind
                        // a UI that already reported failure: stop fully.
                        stopDiscovery()
                        onError("Peer resolve failed: $errorCode")
                    }
                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        if (!current()) return
                        val host = serviceInfo.host?.hostAddress ?: return
                        val id = serviceInfo.serviceName.substringAfterLast('-')
                        onPeer(Peer(serviceInfo.serviceName, host, serviceInfo.port, id))
                    }
                })
            }
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                if (!current()) return
                stopDiscovery()
                onError("Discovery start failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                runCatching { nsd.stopServiceDiscovery(this) }
                if (discoveryListener === this) discoveryListener = null
                releaseMulticastLockIfIdle()
            }
        }
        discoveryListener = listener
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stopDiscovery() {
        discoveryGeneration++
        discoveryListener?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discoveryListener = null
        releaseMulticastLockIfIdle()
    }

    /** Starts a local TCP receiver and advertises it through multicast DNS. */
    fun startHosting(onAuthenticated: (Session) -> Unit, onError: (String) -> Unit = {}) {
        stopHosting()
        acquireMulticastLock()
        Thread({
            try {
                val listener = ServerSocket(0)
                server = listener
                val info = NsdServiceInfo().apply {
                    serviceName = "ProTransfer-${TransferIdentityStore.deviceId(context)}"
                    serviceType = SERVICE_TYPE
                    port = listener.localPort
                }
                val registration = object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                    override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        onError("Local service registration failed: $errorCode")
                    }
                    override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                    override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                }
                registrationListener = registration
                nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, registration)
                while (!listener.isClosed) {
                    val socket = listener.accept()
                    val socketKey = "host-${System.identityHashCode(socket)}"
                    sockets[socketKey] = socket
                    Thread({
                        try {
                            socket.soTimeout = 120_000
                            socket.tcpNoDelay = true
                            socket.keepAlive = true
                            val authenticated = serverHandshake(socket)
                            val peer = Peer("Trusted device", socket.inetAddress.hostAddress ?: "", socket.port, authenticated.second.deviceId)
                            onAuthenticated(Session(socket, authenticated.first, peer))
                        } catch (t: Throwable) {
                            runCatching { socket.close() }
                            sockets.remove(socketKey)
                            onError("Secure connection rejected: ${t.message ?: "authentication failed"}")
                        }
                    }, "ProTransfer-peer-auth").start()
                }
            } catch (t: Throwable) {
                if (server?.isClosed != true) onError("Local receiver failed: ${t.message ?: "unknown error"}")
                releaseMulticastLockIfIdle()
            }
        }, "ProTransfer-listener").start()
    }

    fun stopHosting() {
        server?.let { runCatching { it.close() } }
        server = null
        registrationListener?.let { runCatching { nsd.unregisterService(it) } }
        registrationListener = null
        sockets.values.forEach { runCatching { it.close() } }
        sockets.clear()
        releaseMulticastLockIfIdle()
    }

    fun connect(peer: Peer): Session {
        val socket = Socket().apply {
            connect(java.net.InetSocketAddress(peer.host, peer.port), 5_000)
            soTimeout = 120_000; tcpNoDelay = true; keepAlive = true
        }
        val socketKey = "client-${System.identityHashCode(socket)}"
        sockets[socketKey] = socket
        return try {
            val (key, remote) = clientHandshake(socket)
            require(remote.deviceId == peer.deviceId) {
                "Connected device is not the one you selected. Transfer stopped."
            }
            Session(socket, key, peer)
        } catch (t: Throwable) {
            runCatching { socket.close() }
            sockets.remove(socketKey)
            throw t
        }
    }

    private data class Hello(
        val deviceId: String, val fingerprint: String, val identity: ByteArray,
        val ephemeral: ByteArray, val nonce: ByteArray
    )

    private fun ownHello(): Pair<Hello, java.security.KeyPair> {
        val identity = TransferIdentityStore.publicKeyEncoded()
        val ephemeral = ProTransferCrypto.newEphemeralKeyPair()
        val hello = Hello(
            TransferIdentityStore.deviceId(context),
            TransferIdentityStore.fingerprint(context),
            identity,
            ephemeral.public.encoded,
            ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        )
        return hello to ephemeral
    }

    private fun writeHello(out: DataOutputStream, hello: Hello) {
        val json = JSONObject()
            .put("deviceId", hello.deviceId)
            .put("fingerprint", hello.fingerprint)
            .put("identity", b64(hello.identity))
            .put("ephemeral", b64(hello.ephemeral))
            .put("nonce", b64(hello.nonce))
            .toString().toByteArray(Charsets.UTF_8)
        writeFrame(out, json)
    }

    private fun readHello(input: DataInputStream): Hello {
        val json = JSONObject(String(readFrame(input), Charsets.UTF_8))
        val identity = unb64(json.getString("identity"))
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(identity).hex().uppercase()
        require(unb64(json.getString("nonce")).size == 32) { "Invalid peer nonce" }
        require(fingerprint == json.getString("fingerprint")) { "Peer identity fingerprint mismatch" }
        require(json.getString("deviceId") == fingerprint.take(12)) { "Peer device ID mismatch" }
        return Hello(json.getString("deviceId"), fingerprint, identity,
            unb64(json.getString("ephemeral")), unb64(json.getString("nonce")))
    }

    private fun transcript(initiator: Hello, responder: Hello): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeUTF("ProTransfer/v1/authenticated-handshake")
            listOf(initiator, responder).forEach {
                listOf(it.deviceId.toByteArray(), it.identity, it.ephemeral, it.nonce).forEach { part ->
                    data.writeInt(part.size); data.write(part)
                }
            }
        }
        return out.toByteArray()
    }

    private fun trustedKey(hello: Hello): PublicKey {
        val trusted = TransferIdentityStore.trusted(context)
            .firstOrNull { it.fingerprint == hello.fingerprint && it.id == hello.deviceId }
            ?: throw SecurityException("Device is not trusted. Pair and compare its fingerprint first.")
        require(trusted.publicKey == Base64.encodeToString(hello.identity, Base64.NO_WRAP)) {
            "Trusted identity key changed"
        }
        return ProTransferCrypto.decodeEcPublicKey(hello.identity)
    }

    private fun clientHandshake(socket: Socket): Pair<SecretKey, Hello> {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        val (local, ephemeral) = ownHello()
        writeHello(out, local); out.flush()
        val remote = readHello(input)
        val trusted = trustedKey(remote)
        val transcript = transcript(local, remote)
        val remoteSignature = readFrame(input)
        require(ProTransferCrypto.verifyTranscript(transcript, remoteSignature, trusted)) {
            "Receiver identity signature is invalid"
        }
        writeFrame(out, TransferIdentityStore.signChallenge(transcript)); out.flush()
        require(String(readFrame(input), Charsets.UTF_8) == "AUTH_OK") { "Peer rejected authentication" }
        return ProTransferCrypto.deriveSessionKey(ephemeral.private,
            ProTransferCrypto.decodeEcPublicKey(remote.ephemeral), ProTransferCrypto.sha256(transcript)) to remote
    }

    private fun serverHandshake(socket: Socket): Pair<SecretKey, Hello> {
        val input = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
        val remote = readHello(input)
        val trusted = trustedKey(remote)
        val (local, ephemeral) = ownHello()
        val transcript = transcript(remote, local)
        writeHello(out, local)
        writeFrame(out, TransferIdentityStore.signChallenge(transcript))
        out.flush()
        val remoteSignature = readFrame(input)
        require(ProTransferCrypto.verifyTranscript(transcript, remoteSignature, trusted)) {
            "Sender identity signature is invalid"
        }
        writeFrame(out, "AUTH_OK".toByteArray(Charsets.UTF_8)); out.flush()
        return ProTransferCrypto.deriveSessionKey(ephemeral.private,
            ProTransferCrypto.decodeEcPublicKey(remote.ephemeral), ProTransferCrypto.sha256(transcript)) to remote
    }

    /**
     * Sends a file as independently authenticated AES-GCM chunks. A receiver
     * resumes from its existing .part file length; no complete file is buffered.
     */
    fun sendFile(session: Session, source: Uri, transferId: String = UUID.randomUUID().toString(),
                 onProgress: (Long, Long) -> Unit = { _, _ -> }): String {
        require(runCatching { UUID.fromString(transferId) }.isSuccess) { "Invalid transfer ID" }
        val resolver = context.contentResolver
        val sourceDocument = if (source.scheme == "file") DocumentFile.fromFile(java.io.File(source.path ?: "")) else DocumentFile.fromSingleUri(context, source)
        val name = safeName(sourceDocument?.name ?: "received-file")
        val size = resolver.openAssetFileDescriptor(source, "r")?.use { it.length } ?: -1L
        require(size >= 0) { "Source size is unavailable" }
        val savedSourceUri = history().firstOrNull { it.id == transferId }?.sourceUri
        persistRecord(TransferRecord(transferId, session.peer.deviceId, name, size, 0L, "Queued", System.currentTimeMillis(), savedSourceUri))
        val digest = resolver.openInputStream(source)!!.use { stream ->
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(CHUNK_SIZE)
            while (true) { val n = stream.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
            md.digest().hex()
        }
        val input = DataInputStream(BufferedInputStream(session.socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(session.socket.getOutputStream()))
        writeFrame(out, JSONObject().put("id", transferId).put("name", name)
            .put("size", size).put("sha256", digest).toString().toByteArray())
        out.flush()
        val reply = String(readFrame(input), Charsets.UTF_8)
        if (reply.startsWith("ERROR:")) {
            throw IllegalStateException("Receiver refused the file: " + reply.removePrefix("ERROR:").trim())
        }
        val offset = reply.removePrefix("OK:").toLongOrNull()
            ?: throw IllegalStateException("Receiver sent an invalid reply")
        require(offset in 0..size) { "Invalid resume offset" }
        resolver.openInputStream(source)!!.use { file ->
            skipFully(file, offset)
            var sent = offset
            var lastPersisted = offset
            var lastPersistAtMs = 0L
            var index = offset / CHUNK_SIZE
            val buffer = ByteArray(CHUNK_SIZE)
            while (sent < size) {
                val wanted = minOf(buffer.size.toLong(), size - sent).toInt()
                var count = 0
                while (count < wanted) {
                    val n = file.read(buffer, count, wanted - count)
                    if (n < 0) throw java.io.EOFException("Source changed during transfer")
                    count += n
                }
                val aad = chunkAad(transferId, name, size, digest, index, sent, count)
                val sealed = ProTransferCrypto.seal(buffer.copyOf(count), session.key, aad)
                out.writeLong(index); out.writeLong(sent); out.writeInt(count)
                writeFrame(out, sealed.nonce); writeFrame(out, sealed.ciphertext); out.flush()
                sent += count; index++
                // Persist at most ~2x/second (whole-history JSON commit per
                // chunk measurably slows the transfer); final state always.
                val nowMs = System.currentTimeMillis()
                if (sent == size || nowMs - lastPersistAtMs >= 500L) {
                    lastPersistAtMs = nowMs
                    lastPersisted = sent
                    persistRecord(TransferRecord(transferId, session.peer.deviceId, name, size, sent, "Transferring", System.currentTimeMillis(), savedSourceUri))
                }
                onProgress(sent, size)
            }
        }
        writeFrame(out, "FILE_END".toByteArray()); out.flush()
        val result = String(readFrame(input), Charsets.UTF_8)
        if (result.startsWith("ERROR:")) {
            throw IllegalStateException("Receiver could not save the file: " +
                result.removePrefix("ERROR:").trim())
        }
        require(result == digest) { "Receiver SHA-256 mismatch" }
        persistRecord(TransferRecord(transferId, session.peer.deviceId, name, size, size, "Completed", System.currentTimeMillis(), savedSourceUri))
        return digest
    }

    /** Writes into a caller-selected app-private destination directory; .part survives disconnect for resume. */
    private fun receiveFile(
        session: Session,
        destinationDirectory: File,
        onProgress: (Long, Long) -> Unit,
        validateDestination: (String) -> Unit,
        finalizeDestination: (File, TransferRecord, String) -> Unit
    ): TransferRecord {
        require(destinationDirectory.exists() || destinationDirectory.mkdirs()) { "Cannot create staging folder" }
        val input = DataInputStream(BufferedInputStream(session.socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(session.socket.getOutputStream()))
        val meta = JSONObject(String(readFrame(input), Charsets.UTF_8))
        val id = meta.optString("id")
        val name: String
        val size: Long
        val expectedHash: String
        val part: File
        val offset: Long
        try {
            require(runCatching { UUID.fromString(id) }.isSuccess) { "Invalid transfer ID" }
            name = safeName(meta.getString("name"))
            size = meta.getLong("size")
            expectedHash = meta.getString("sha256")
            require(size >= 0) { "Invalid file size" }
            validateDestination(name)
            part = File(destinationDirectory, ".$id.part")
            // Bind the partial file to this exact transfer: if a previous
            // partial belongs to a different file/hash, discard it instead
            // of appending the new file's tail to the old file's prefix.
            val binding = File(destinationDirectory, ".$id.part.meta")
            val expectedBinding = "$name|$size|$expectedHash"
            if (part.exists() && (!binding.exists() || binding.readText() != expectedBinding)) {
                part.delete()
            }
            binding.writeText(expectedBinding)
            offset = if (part.exists()) part.length() else 0L
            require(offset <= size) { "Partial file is larger than source" }
            val available = StatFs(destinationDirectory.absolutePath).availableBytes
            val reserve = minOf(128L * 1024L * 1024L,
                maxOf(8L * 1024L * 1024L, size / 10L))
            require(size - offset <= (available - reserve).coerceAtLeast(0L)) {
                "Not enough free space on the receiving phone"
            }
        } catch (refusal: Throwable) {
            // Tell the sender immediately instead of leaving it hanging.
            runCatching {
                writeFrame(out, ("ERROR: " + (refusal.message ?: "Receiver refused the file")).toByteArray(Charsets.UTF_8))
                out.flush()
            }
            throw refusal
        }
        persistRecord(TransferRecord(id, session.peer.deviceId, name, size, offset, "Transferring", System.currentTimeMillis()))
        writeFrame(out, "OK:$offset".toByteArray(Charsets.UTF_8)); out.flush()
        RandomAccessFileOutput(part, offset).use { file ->
            var received = offset
            var lastPersisted = offset
            var lastPersistAtMs = 0L
            var index = offset / CHUNK_SIZE
            while (received < size) {
                val remoteIndex = input.readLong()
                val remoteOffset = input.readLong()
                val plainSize = input.readInt()
                require(remoteIndex == index && remoteOffset == received && plainSize in 1..CHUNK_SIZE &&
                    plainSize.toLong() <= size - received) { "Invalid chunk sequence" }
                val nonce = readFrame(input)
                val ciphertext = readFrame(input)
                val plain = ProTransferCrypto.open(ProTransferCrypto.SealedMessage(nonce, ciphertext),
                    session.key, chunkAad(id, name, size, expectedHash, index, received, plainSize))
                require(plain.size == plainSize) { "Chunk length mismatch" }
                file.write(plain)
                received += plain.size; index++
                val nowMs = System.currentTimeMillis()
                if (received == size || nowMs - lastPersistAtMs >= 500L) {
                    lastPersistAtMs = nowMs
                    lastPersisted = received
                    persistRecord(TransferRecord(id, session.peer.deviceId, name, size, received, "Transferring", System.currentTimeMillis()))
                }
                onProgress(received, size)
            }
            require(String(readFrame(input), Charsets.UTF_8) == "FILE_END") { "Transfer ended unexpectedly" }
            file.sync()
        }
        val actualHash = FileInputStream(part).use { stream ->
            val md = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(CHUNK_SIZE)
            while (true) { val n = stream.read(buffer); if (n < 0) break; md.update(buffer, 0, n) }
            md.digest().hex()
        }
        if (actualHash != expectedHash) {
            // A corrupt partial must not poison every future resume.
            part.delete()
            File(destinationDirectory, ".$id.part.meta").delete()
            runCatching {
                writeFrame(out, "ERROR: File integrity check failed; please send again".toByteArray(Charsets.UTF_8))
                out.flush()
            }
            throw IllegalStateException("File integrity check failed; partial data discarded, please send again")
        }
        val record = TransferRecord(id, session.peer.deviceId, name, size, size, "Completed", System.currentTimeMillis())
        // Commit to the user-selected SAF destination before acknowledging
        // the sender. On failure the sender gets an explicit ERROR frame
        // (not a hung/reset socket) before the exception propagates; the
        // verified .part is kept so a retry can resume/finalize.
        try {
            finalizeDestination(part, record, actualHash)
        } catch (failure: Throwable) {
            runCatching {
                writeFrame(out, ("ERROR: Could not save to the chosen folder: " +
                    (failure.message ?: "finalize failed")).toByteArray(Charsets.UTF_8))
                out.flush()
            }
            throw failure
        }
        persistRecord(record)
        writeFrame(out, actualHash.toByteArray()); out.flush()
        part.delete()
        File(destinationDirectory, ".$id.part.meta").delete()
        return record
    }

    /** Receive into a user-granted SAF tree. Interrupted encrypted chunks remain in app-private staging for resume. */
    fun receiveFileToTree(session: Session, destinationTree: Uri,
                          onProgress: (Long, Long) -> Unit = { _, _ -> }): TransferRecord {
        val tree = (if (destinationTree.scheme == "file") {
            destinationTree.path?.let { DocumentFile.fromFile(java.io.File(it)) }
        } else {
            DocumentFile.fromTreeUri(context, destinationTree)
        }) ?: throw IllegalArgumentException("Invalid destination folder")
        require(tree.isDirectory && tree.canWrite()) { "Destination folder is not writable" }
        val staging = File(context.filesDir, "protransfer-incoming").apply { mkdirs() }
        return receiveFile(session, staging, onProgress,
            validateDestination = { name ->
                require(tree.findFile(name) == null) { "Destination already contains this filename" }
            },
            finalizeDestination = { part, record, expectedHash ->
                require(tree.findFile(record.fileName) == null) {
                    "Destination already contains this filename"
                }
                val target = tree.createFile("application/octet-stream", record.fileName)
                    ?: throw java.io.IOException("Could not create destination file")
                try {
                    context.contentResolver.openOutputStream(target.uri, "w")!!.use { output ->
                        FileInputStream(part).use { input -> input.copyTo(output, CHUNK_SIZE) }
                    }
                    val verification = MessageDigest.getInstance("SHA-256")
                    var verifiedBytes = 0L
                    context.contentResolver.openInputStream(target.uri)?.use { input ->
                        val buffer = ByteArray(CHUNK_SIZE)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            verification.update(buffer, 0, count)
                            verifiedBytes += count
                        }
                    } ?: throw java.io.IOException("Could not read back the saved destination file")
                    require(verifiedBytes == record.bytes && verification.digest().hex() == expectedHash) {
                        "Saved destination verification failed; received file was not committed"
                    }
                } catch (t: Throwable) {
                    target.delete()
                    throw t
                }
            }
        )
    }

    fun pause(session: Session, record: TransferRecord) {
        runCatching { session.socket.close() }
        persistRecord(record.copy(state = "Paused", updatedAt = System.currentTimeMillis()))
    }

    @Synchronized
    fun history(): List<TransferRecord> {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("records", "[]") ?: "[]"
        return runCatching {
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let {
                TransferRecord(it.getString("id"), it.getString("peerId"), it.getString("fileName"),
                    it.getLong("bytes"), it.getLong("transferred"), it.getString("state"), it.getLong("updatedAt"), it.optString("sourceUri").takeIf { value -> value.isNotBlank() })
            } }.sortedByDescending { it.updatedAt }
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun persistRecord(record: TransferRecord) {
        val all = (listOf(record) + history().filterNot { it.id == record.id }).take(100)
        val arr = org.json.JSONArray()
        all.forEach { arr.put(JSONObject().put("id", it.id).put("peerId", it.peerId)
            .put("fileName", it.fileName).put("bytes", it.bytes).put("transferred", it.transferred)
            .put("state", it.state).put("updatedAt", it.updatedAt).put("sourceUri", it.sourceUri ?: "")) }
        check(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("records", arr.toString()).commit()) {
            "Could not persist transfer history"
        }
    }

    private fun chunkAad(id: String, name: String, size: Long, digest: String, index: Long, offset: Long, length: Int) =
        "ProTransfer/v1|$id|$name|$size|$digest|$index|$offset|$length".toByteArray(Charsets.UTF_8)

    private fun writeFrame(out: DataOutputStream, bytes: ByteArray) {
        require(bytes.size <= MAX_FRAME) { "Protocol frame too large" }
        out.writeInt(bytes.size); out.write(bytes)
    }
    private fun readFrame(input: DataInputStream): ByteArray {
        val size = input.readInt()
        require(size in 1..MAX_FRAME) { "Invalid protocol frame size" }
        return ByteArray(size).also(input::readFully)
    }
    private fun b64(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun unb64(value: String) = Base64.decode(value, Base64.NO_WRAP)
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    private fun safeName(value: String): String {
        var clean = value.replace('\\', '_').replace('/', '_')
            .filter { !it.isISOControl() }.trim().trim('.')
        require(clean.isNotBlank()) { "Unsafe file name" }
        // Keep the name within filesystem limits (bytes, not chars),
        // preserving the extension.
        if (clean.toByteArray(Charsets.UTF_8).size > 180) {
            val ext = clean.substringAfterLast('.', "").let { if (it.isNotBlank() && it.length <= 10) ".$it" else "" }
            var base = clean.removeSuffix(ext)
            while ((base + ext).toByteArray(Charsets.UTF_8).size > 180 && base.isNotEmpty()) {
                base = base.dropLast(1)
            }
            clean = base.trim().ifBlank { "file" } + ext
        }
        return clean
    }
    private fun skipFully(input: java.io.InputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) { if (input.read() < 0) throw java.io.EOFException(); left-- } else left -= skipped
        }
    }
}

/** File-backed random append writer; existing bytes are retained for resume. */
private class RandomAccessFileOutput(file: File, offset: Long) : java.io.Closeable {
    private val handle = java.io.RandomAccessFile(file, "rw")
    init { require(offset <= handle.length()); handle.seek(offset) }
    fun write(bytes: ByteArray) = handle.write(bytes)
    fun sync() = handle.fd.sync()
    override fun close() = handle.close()
}

