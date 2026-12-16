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
    }

    @Test fun rejectsPathTraversalOutsideRoot() {
        val root = File("/storage/emulated/0")
        val escape = File(root, "../data/local/tmp")
        assertFalse(InternalStoragePolicy.isChildOf(root, escape))
    }
}
