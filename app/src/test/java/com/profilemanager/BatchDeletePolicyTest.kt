package com.profilemanager

import org.junit.Assert.assertEquals
import org.junit.Test

class BatchDeletePolicyTest {
    @Test fun keepsAllOrdinarySelectedItems() {
        val selected = listOf("a.txt", "b.jpg", "folder")
        assertEquals(selected, deletableSelection(selected) { false })
    }

    @Test fun excludesProtectedItemsButKeepsOtherSelection() {
        val selected = listOf("photo.jpg", "Android/data", "notes.txt", "Android/obb")
        assertEquals(listOf("photo.jpg", "notes.txt"),
            deletableSelection(selected) { it.startsWith("Android/") })
    }

    @Test fun emptySelectionStaysEmpty() {
        assertEquals(emptyList<String>(), deletableSelection(emptyList()) { true })
    }

    @Test fun allProtectedSelectionProducesNoDeleteTargets() {
        assertEquals(emptyList<String>(),
            deletableSelection(listOf("Android/data", "Android/obb")) { true })
    }
}
