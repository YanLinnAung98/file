package com.profilemanager

/**
 * Removes exactly one page by its stable list position.
 *
 * Do not use filterNot { it == selectedPage } here: two tabs may point to
 * the same folder and therefore compare equal while still being distinct tabs.
 */
internal fun <T> removePageAtIndex(pages: List<T>, index: Int): List<T> {
    if (index !in pages.indices) return pages
    return pages.toMutableList().also { it.removeAt(index) }
}
