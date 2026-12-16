package com.profilemanager

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class InternalStoragePolicyTest {
    @Test fun blocksAndroidDataRootAndChildren() {
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Android/data"))
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Android/data/com.example"))
    }

    @Test fun blocksAndroidObbRootAndChildren() {
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Android/obb"))
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Android/obb/com.example"))
    }

    @Test fun permitsOrdinarySharedStorageFolders() {
        assertFalse(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Download"))
        assertFalse(InternalStoragePolicy.isProtectedPath("/storage/emulated/0/Android/media"))
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/ABCD-1234/Android/data/com.example"))
        assertTrue(InternalStoragePolicy.isProtectedPath("/storage/ABCD-1234/Android/obb/com.example"))
    }

    @Test fun blocksProtectedSafDocumentIds() {
        assertTrue(InternalStoragePolicy.isProtectedDocumentId("primary:Android/data/com.example"))
        assertTrue(InternalStoragePolicy.isProtectedDocumentId("primary:Android/obb/com.example"))
        assertFalse(InternalStoragePolicy.isProtectedDocumentId("primary:Android/media/com.example"))
        assertTrue(InternalStoragePolicy.isProtectedDocumentId("ABCD-1234:Android/data/com.example"))
        assertTrue(InternalStoragePolicy.isProtectedDocumentId("ABCD-1234:Android/obb/com.example"))
        assertFalse(InternalStoragePolicy.isProtectedDocumentId("ABCD-1234:Android/media/com.example"))
    }

    @Test fun validatesRenameNames() {
        assertTrue(InternalStoragePolicy.validateRenameName("", "old.txt", emptyList()) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("   ", "old.txt", emptyList()) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("../escape", "old.txt", emptyList()) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("new\\name", "old.txt", emptyList()) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("report.txt", "old.txt", listOf("REPORT.TXT")) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("old.txt", "old.txt", emptyList()) != null)
        assertTrue(InternalStoragePolicy.validateRenameName("new.txt", "old.txt", listOf("other.txt")) == null)
    }

    @Test fun rejectsPathTraversalOutsideRoot() {
        val root = File("/storage/emulated/0")
        val escape = File(root, "../data/local/tmp")
        assertFalse(InternalStoragePolicy.isChildOf(root, escape))
    }
}
