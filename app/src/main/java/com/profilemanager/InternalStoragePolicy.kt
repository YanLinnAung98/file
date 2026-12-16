package com.profilemanager

import java.io.File

object InternalStoragePolicy {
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
