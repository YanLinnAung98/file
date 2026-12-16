package com.profilemanager

import java.io.File

object InternalStoragePolicy {
    fun validateRenameName(newName: String, currentName: String, siblingNames: List<String>): String? {
        if (newName.isBlank()) return "Name cannot be empty."
        if (newName == "." || newName == "..") return "That name is not allowed."
        if (newName.length > 255) return "Name is too long (maximum 255 characters)."
        if (newName.any { it == '/' || it == 92.toChar() || it == 0.toChar() || it.isISOControl() }) {
            return "Name contains a character that is not allowed."
        }
        if (newName == currentName) return "Enter a different name."
        if (siblingNames.any { it.equals(newName, ignoreCase = true) }) return "An item with that name already exists."
        return null
    }

    fun isProtectedDocumentId(documentId: String): Boolean {
        val separator = documentId.indexOf(':')
        if (separator <= 0) return false
        val volume = documentId.substring(0, separator)
        if (!volume.equals("primary", ignoreCase = true)) return false
        val relative = documentId.substring(separator + 1).replace(92.toChar(), '/').trim('/')
        return isProtectedPath("/storage/emulated/0/$relative")
    }

    fun isProtectedPath(path: String): Boolean {
        val normalized = path.replace(92.toChar(), '/').trimEnd('/').lowercase()
        return normalized == "/storage/emulated/0/android/data" ||
            normalized.startsWith("/storage/emulated/0/android/data/") ||
            normalized == "/storage/emulated/0/android/obb" ||
            normalized.startsWith("/storage/emulated/0/android/obb/")
    }

    fun isChildOf(root: File, candidate: File): Boolean {
        val canonicalRoot = root.canonicalFile
        val canonicalCandidate = candidate.canonicalFile
        return canonicalCandidate != canonicalRoot &&
            canonicalCandidate.toPath().startsWith(canonicalRoot.toPath()) &&
            !isProtectedPath(canonicalCandidate.path)
    }
}
