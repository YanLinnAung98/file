package com.profilemanager

import java.io.File

object InternalStoragePolicy {
    fun validateRenameName(newName: String, currentName: String, siblingNames: List<String>): String? {
        if (newName.isBlank()) return "Name cannot be empty."
        if (newName == "." || newName == "..") return "That name is not allowed."
        // Filesystem limit is 255 BYTES (UTF-8), not characters — Burmese
        // names hit it far earlier than the character count suggests.
        if (newName.toByteArray(Charsets.UTF_8).size > 255) {
            return "Name is too long (maximum 255 bytes). • နာမည် ရှည်လွန်းသည်။"
        }
        if (newName.any { it == '/' || it == 92.toChar() || it == 0.toChar() || it.isISOControl() }) {
            return "Name contains a character that is not allowed."
        }
        if (newName == currentName) return "Enter a different name."
        // A case-only rename (Photo.jpg -> photo.jpg) is legitimate: the
        // only case-insensitive clash is the item's own current name.
        val caseOnlyRename = newName.equals(currentName, ignoreCase = true)
        if (siblingNames.any {
                it.equals(newName, ignoreCase = true) &&
                    !(caseOnlyRename && it.equals(currentName, ignoreCase = true))
            }) return "An item with that name already exists."
        return null
    }

    fun isProtectedDocumentId(documentId: String): Boolean {
        val separator = documentId.indexOf(':')
        if (separator <= 0) return false
        val volume = documentId.substring(0, separator)
        if (!volume.matches(Regex("[A-Za-z0-9._-]+"))) return false
        val relative = documentId.substring(separator + 1).replace(92.toChar(), '/').trim('/')
        val storagePath = if (volume.equals("primary", ignoreCase = true)) "/storage/emulated/0/$relative" else "/storage/$volume/$relative"
        return isProtectedPath(storagePath)
    }

    fun isProtectedPath(path: String): Boolean {
        val normalized = path.replace(92.toChar(), '/').trimEnd('/').lowercase()
        if (!normalized.startsWith("/storage/")) return false
        // Cover every alias of the same protected folders: removable
        // volumes, /storage/emulated/<any user id>, and the
        // /storage/self/primary symlink alias.
        val removableVolumePath = Regex("^/storage/[^/]+/android/(data|obb)(/.*)?$").matches(normalized)
        val emulatedPath = Regex("^/storage/emulated/[^/]+/android/(data|obb)(/.*)?$").matches(normalized)
        val selfPrimaryPath = Regex("^/storage/self/primary/android/(data|obb)(/.*)?$").matches(normalized)
        return emulatedPath || selfPrimaryPath || removableVolumePath
    }

    fun isChildOf(root: File, candidate: File): Boolean {
        val canonicalRoot = root.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        return canonicalCandidate != canonicalRoot &&
            canonicalCandidate.toPath().startsWith(canonicalRoot.toPath()) &&
            !isProtectedPath(canonicalCandidate.path)
    }
}
