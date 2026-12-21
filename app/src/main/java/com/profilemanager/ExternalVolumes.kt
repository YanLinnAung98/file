package com.profilemanager

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File

/**
 * Live detection of removable volumes (USB OTG stick / SD card).
 *
 * Root cause of the v0.5.0 bug: the app never asked Android which volumes
 * are mounted. The USB pane only ever showed a folder the user had picked
 * manually through the SAF picker at some earlier point, so a freshly
 * plugged stick was invisible even though the phone itself saw it.
 *
 * This object is the single source of truth: StorageManager.storageVolumes
 * (non-primary volumes), with a /storage directory scan as a fallback for
 * OEMs (e.g. MIUI/HyperOS) whose volume list can lag behind the mount.
 * Call [list] from a background dispatcher: it stats filesystems.
 */
internal data class ExternalVolumeInfo(
    /** Volume UUID as Android reports it, e.g. "1234-ABCD". Null only if unknown. */
    val uuid: String?,
    /** Human label from Android, e.g. "USB storage" or the stick's label. */
    val description: String,
    /** Mount path such as /storage/1234-ABCD, when known. */
    val path: String?,
    val totalBytes: Long,
    val freeBytes: Long,
    /** Environment.MEDIA_* state: mounted, mounted_ro, unmounted, ... */
    val state: String,
    val isRemovable: Boolean
) {
    val mounted: Boolean
        get() = state == Environment.MEDIA_MOUNTED || state == Environment.MEDIA_MOUNTED_READ_ONLY
    val readOnly: Boolean
        get() = state == Environment.MEDIA_MOUNTED_READ_ONLY
    /** True only when mounted read-write; destinations must check this. */
    val writable: Boolean
        get() = state == Environment.MEDIA_MOUNTED

    /** Stable identity for matching panes/grants to this volume. */
    val key: String get() = (uuid ?: path ?: description).lowercase()
}

internal object ExternalVolumes {

    fun list(context: Context): List<ExternalVolumeInfo> {
        val found = LinkedHashMap<String, ExternalVolumeInfo>()
        runCatching {
            val manager = context.getSystemService(StorageManager::class.java)
            manager?.storageVolumes.orEmpty().forEach { volume ->
                if (volume.isPrimary) return@forEach
                // Only removable media belongs in the USB/SD pane; adopted/
                // internal extra volumes must not masquerade as a stick.
                if (!runCatching { volume.isRemovable }.getOrDefault(false)) return@forEach
                val uuid = runCatching { volume.uuid }.getOrNull()?.takeIf { it.isNotBlank() }
                val directory: File? = when {
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                        runCatching { volume.directory }.getOrNull()
                    uuid != null -> File("/storage/$uuid")
                    else -> null
                }
                val path = directory?.absolutePath
                val state = when {
                    directory != null -> runCatching {
                        Environment.getExternalStorageState(directory)
                    }.getOrDefault(Environment.MEDIA_UNKNOWN)
                    else -> Environment.MEDIA_UNKNOWN
                }
                val label = runCatching { volume.getDescription(context) }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                // Require a truly mounted volume. The one exception: some
                // OEMs report MEDIA_UNKNOWN for a mounted stick — accept it
                // only with a real label AND an existing, listable mount
                // directory, never on the volume entry alone.
                val mountedState = state == Environment.MEDIA_MOUNTED ||
                    state == Environment.MEDIA_MOUNTED_READ_ONLY
                val unknownButPresent = state == Environment.MEDIA_UNKNOWN &&
                    label != null && directory?.isDirectory == true &&
                    runCatching { directory?.listFiles() != null }.getOrDefault(false)
                if (!mountedState && !unknownButPresent) return@forEach
                val description = label ?: "USB / SD Storage"
                val (total, free) = capacityOf(path)
                val info = ExternalVolumeInfo(
                    uuid = uuid,
                    description = description,
                    path = path,
                    totalBytes = total,
                    freeBytes = free,
                    // Unknown-but-present stays UNKNOWN (mounted=false):
                    // shown for browsing via SAF, never assumed writable.
                    state = state,
                    isRemovable = runCatching { volume.isRemovable }.getOrDefault(true)
                )
                found[info.key] = info
            }
        }
        // Fallback: some OEM builds mount OTG under /storage/<uuid> before
        // (or without) updating storageVolumes. Listing /storage is cheap
        // and harmless when permission hides the entries.
        runCatching {
            File("/storage").listFiles().orEmpty().forEach { entry ->
                val name = entry.name
                if (!entry.isDirectory) return@forEach
                if (name.equals("emulated", true) || name.equals("self", true) ||
                    name.equals("primary", true) || name.startsWith(".")
                ) return@forEach
                val key = name.lowercase()
                if (found.containsKey(key)) return@forEach
                val state = runCatching { Environment.getExternalStorageState(entry) }
                    .getOrDefault(Environment.MEDIA_UNKNOWN)
                if (state != Environment.MEDIA_MOUNTED &&
                    state != Environment.MEDIA_MOUNTED_READ_ONLY
                ) return@forEach
                val (total, free) = capacityOf(entry.absolutePath)
                found[key] = ExternalVolumeInfo(
                    uuid = name,
                    description = "USB / SD Storage",
                    path = entry.absolutePath,
                    totalBytes = total,
                    freeBytes = free,
                    state = state,
                    isRemovable = true
                )
            }
        }
        return found.values.sortedBy { it.description.lowercase() }
    }

    private fun capacityOf(path: String?): Pair<Long, Long> {
        if (path.isNullOrBlank()) return 0L to 0L
        return runCatching {
            val stats = StatFs(path)
            stats.totalBytes to stats.availableBytes
        }.getOrDefault(0L to 0L)
    }

    /**
     * Direct File root for this volume when Android lets the app use plain
     * file access: All-files access on Android 11+, legacy storage
     * permission on Android 9 and below, or a genuinely readable mount.
     * Returns null when a one-time SAF grant is the only route.
     */
    fun directRootFile(context: Context, volume: ExternalVolumeInfo): File? {
        val path = volume.path ?: volume.uuid?.let { "/storage/$it" } ?: return null
        val root = File(path)
        if (!root.isDirectory) return null
        val allFiles = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            Environment.isExternalStorageManager()
        val legacy = Build.VERSION.SDK_INT <= Build.VERSION_CODES.P &&
            context.checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (allFiles || legacy) {
            // Verify the mount is actually readable right now (it may have
            // been ejected between listing and opening).
            val readableNow = runCatching { root.canRead() && root.listFiles() != null }
                .getOrDefault(false)
            return if (readableNow) root else null
        }
        // A few OEMs expose a readable OTG mount without either grant.
        val readable = runCatching { root.canRead() && root.listFiles() != null }
            .getOrDefault(false)
        return if (readable) root else null
    }

    /**
     * Direct root verified writable RIGHT NOW, for use as a copy
     * destination. Null for read-only mounts or when SAF is the only route.
     */
    fun directWritableRootFile(context: Context, volume: ExternalVolumeInfo): File? {
        if (!volume.writable) return null
        val root = directRootFile(context, volume) ?: return null
        return if (runCatching { root.canWrite() }.getOrDefault(false)) root else null
    }

    /** Persisted SAF tree grant for this exact volume, if the user allowed it before. */
    fun persistedTreeUri(context: Context, volume: ExternalVolumeInfo): Uri? {
        val uuid = volume.uuid ?: return null
        return context.contentResolver.persistedUriPermissions.firstOrNull { permission ->
            permission.isReadPermission && volumeKeyOfUri(permission.uri)?.equals(uuid, true) == true
        }?.uri
    }

    /**
     * Initial URI that pre-points the SAF folder picker at this volume's
     * root, so the one-time allow step is "tap Use this folder -> Allow"
     * instead of hunting through the picker.
     */
    fun safInitialUri(volume: ExternalVolumeInfo): Uri? {
        val uuid = volume.uuid ?: return null
        return runCatching {
            val tree = DocumentsContract.buildTreeDocumentUri(
                "com.android.externalstorage.documents", "$uuid:"
            )
            DocumentsContract.buildDocumentUriUsingTree(tree, "$uuid:")
        }.getOrNull()
    }

    /**
     * Which volume a URI belongs to: "primary" for phone storage, the UUID
     * for USB/SD, or null when it cannot be told (e.g. MediaStore URIs).
     */
    fun volumeKeyOfUri(uri: Uri): String? {
        return when (uri.scheme) {
            "file" -> {
                val segments = uri.pathSegments
                if (segments.size >= 2 && segments[0] == "storage") {
                    when {
                        segments[1].equals("emulated", true) -> "primary"
                        segments[1].equals("self", true) -> "primary"
                        else -> segments[1]
                    }
                } else null
            }
            "content" -> {
                val documentId = runCatching { DocumentsContract.getTreeDocumentId(uri) }.getOrNull()
                    ?: runCatching { DocumentsContract.getDocumentId(uri) }.getOrNull()
                    ?: return null
                documentId.substringBefore(':').takeIf { it.isNotBlank() }
            }
            else -> null
        }
    }

    fun isUriOnVolume(uri: Uri, volume: ExternalVolumeInfo): Boolean {
        val key = volumeKeyOfUri(uri) ?: return false
        val uuid = volume.uuid ?: return false
        return key.equals(uuid, ignoreCase = true)
    }
}
