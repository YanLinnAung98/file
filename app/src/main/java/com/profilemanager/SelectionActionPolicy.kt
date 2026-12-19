package com.profilemanager

/**
 * Centralized enablement rules for the selection toolbar and its More menu.
 * Keeps long-press and tap-to-select behavior consistent for single and
 * multi-selection, including folders that cannot be shared as file streams.
 */
internal data class SelectionActionPolicy(
    val canCopyOrMove: Boolean,
    val canShare: Boolean,
    val canOpen: Boolean,
    val canManageSingleItem: Boolean
)

internal fun selectionActionPolicy(selectedCount: Int, selectedFileCount: Int): SelectionActionPolicy {
    val hasSelection = selectedCount > 0
    val singleFile = selectedCount == 1 && selectedFileCount == 1
    return SelectionActionPolicy(
        canCopyOrMove = hasSelection,
        canShare = hasSelection && selectedFileCount == selectedCount,
        canOpen = singleFile,
        canManageSingleItem = selectedCount == 1
    )
}
