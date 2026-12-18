package com.profilemanager

import org.junit.Assert.assertEquals
import org.junit.Test

class SelectionActionPolicyTest {
    @Test fun emptySelectionDisablesEveryAction() {
        assertEquals(
            SelectionActionPolicy(false, false, false, false),
            selectionActionPolicy(selectedCount = 0, selectedFileCount = 0)
        )
    }

    @Test fun singleFileEnablesShareOpenAndSingleItemManagement() {
        assertEquals(
            SelectionActionPolicy(true, true, true, true),
            selectionActionPolicy(selectedCount = 1, selectedFileCount = 1)
        )
    }

    @Test fun singleFolderCanBeManagedButNotSharedOrOpenedAsFile() {
        assertEquals(
            SelectionActionPolicy(true, false, false, true),
            selectionActionPolicy(selectedCount = 1, selectedFileCount = 0)
        )
    }

    @Test fun mixedSelectionCanBeCopiedButNotSharedOrOpened() {
        assertEquals(
            SelectionActionPolicy(true, false, false, false),
            selectionActionPolicy(selectedCount = 3, selectedFileCount = 2)
        )
    }

    @Test fun multipleFilesCanBeSharedButNotOpenedAsSingleItem() {
        assertEquals(
            SelectionActionPolicy(true, true, false, false),
            selectionActionPolicy(selectedCount = 2, selectedFileCount = 2)
        )
    }
}
