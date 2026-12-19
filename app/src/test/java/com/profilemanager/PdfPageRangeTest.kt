package com.profilemanager

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException

class PdfPageRangeTest {
    @Test fun parsesSinglePagesAndRangesInInputOrder() {
        assertEquals(listOf(1, 2, 3, 5, 8, 9, 10), parsePdfPageRange("1-3, 5, 8-10", 10))
    }

    @Test fun removesDuplicatePagesWithoutReordering() {
        assertEquals(listOf(2, 3, 4, 5), parsePdfPageRange("2-4, 3-5, 2", 5))
    }

    @Test fun acceptsExactlyTwoHundredPages() {
        assertEquals(200, parsePdfPageRange("1-200", 200).size)
    }

    @Test fun rejectsMoreThanTwoHundredPages() {
        assertThrows(IOException::class.java) { parsePdfPageRange("1-201", 201) }
        assertThrows(IOException::class.java) { parsePdfPageRange("1-150, 151-201", 201) }
    }

    @Test fun rejectsInvalidAndDescendingRanges() {
        listOf("abc", "1-a", "3-2", "1-2-3", "-2", "0", "11").forEach {
            assertThrows(IOException::class.java) { parsePdfPageRange(it, 10) }
        }
    }

    @Test fun rejectsEmptyInputAndEmptyPdf() {
        assertThrows(IOException::class.java) { parsePdfPageRange("", 10) }
        assertThrows(IOException::class.java) { parsePdfPageRange(" , ", 10) }
        assertThrows(IOException::class.java) { parsePdfPageRange("1", 0) }
    }
}
