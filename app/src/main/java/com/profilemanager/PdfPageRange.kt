package com.profilemanager

import java.io.IOException

internal fun parsePdfPageRange(input: String, pageCount: Int): List<Int> {
    if (pageCount < 1) throw IOException("PDF contains no pages.")
    val pages = linkedSetOf<Int>()
    input.split(',').map { it.trim() }.filter { it.isNotEmpty() }.forEach { part ->
        val bounds = part.split('-').map { it.trim() }
        val start: Int
        val end: Int
        when (bounds.size) {
            1 -> {
                start = bounds[0].toIntOrNull() ?: throw IOException("Invalid page number: $part")
                end = start
            }
            2 -> {
                start = bounds[0].toIntOrNull() ?: throw IOException("Invalid page range: $part")
                end = bounds[1].toIntOrNull() ?: throw IOException("Invalid page range: $part")
            }
            else -> throw IOException("Use page ranges such as 1-3, 5, 8-10.")
        }
        if (start < 1 || end < start || end > pageCount) throw IOException("Page range $part is outside 1-$pageCount.")
        if (end - start >= 200) throw IOException("A single export is limited to 200 pages.")
        for (page in start..end) pages.add(page)
        if (pages.size > 200) throw IOException("A single export is limited to 200 pages.")
    }
    if (pages.isEmpty()) throw IOException("Enter at least one page number.")
    return pages.toList()
}
