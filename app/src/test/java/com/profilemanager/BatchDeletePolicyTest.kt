package com.profilemanager

import org.junit.Assert.assertEquals
import org.junit.Test

class BatchDeletePolicyTest {
    @Test fun keepsAllOrdinarySelectedItems() {
        val selected = listOf("a.txt", "b.jpg", "folder")
        assertEquals(selected, deletableSelection<String>(selected) { _: String -> false })
    }

    @Test fun excludesProtectedItemsButKeepsOtherSelection() {
        val selected = listOf("photo.jpg", "Android/data", "notes.txt", "Android/obb")
        assertEquals(
            listOf("photo.jpg", "notes.txt"),
            deletableSelection<String>(selected) { path: String -> path.startsWith("Android/") }
        )
    }

    @Test fun emptySelectionStaysEmpty() {
        assertEquals(emptyList<String>(), deletableSelection<String>(emptyList()) { _: String -> true })
    }

    @Test fun allProtectedSelectionProducesNoDeleteTargets() {
        assertEquals(
            emptyList<String>(),
            deletableSelection<String>(listOf("Android/data", "Android/obb")) { _: String -> true }
        )
    }
}
