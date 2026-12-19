package com.profilemanager

import org.junit.Assert.assertEquals
import org.junit.Test

class LayerPageOperationsTest {
    @Test fun closingOneOfTwoEqualPagesRemovesOnlyThatIndex() {
        val first = "PHONE:Download"
        val second = "PHONE:Download"
        val third = "USB:Documents"

        val remaining = removePageAtIndex(listOf(first, second, third), 0)

        assertEquals(listOf(second, third), remaining)
        assertEquals(2, remaining.size)
    }

    @Test fun closingMiddlePagePreservesBothNeighborsInOrder() {
        assertEquals(
            listOf("A", "C"),
            removePageAtIndex(listOf("A", "B", "C"), 1)
        )
    }

    @Test fun invalidIndexDoesNotChangePageList() {
        val pages = listOf("A", "B")
        assertEquals(pages, removePageAtIndex(pages, -1))
        assertEquals(pages, removePageAtIndex(pages, 2))
    }

    @Test fun closingLastPageReturnsEmptyList() {
        assertEquals(emptyList<String>(), removePageAtIndex(listOf("only"), 0))
    }
}
