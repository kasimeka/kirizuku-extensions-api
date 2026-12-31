package moe.shizuku.manager.ext.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ListWindowTest {
    private val rowsMax = ListWindow.ROWS_MAX

    @Test
    fun `a list that fits is never asked for again`() {
        assertNull(
            ListWindow(total = 40, offset = 0, loaded = 40).requestFor(first = 25, last = 39)
        )
    }

    @Test
    fun `an empty window of a filled list is asked for from the top`() {
        assertEquals(
            WindowRequest(offset = 0, limit = rowsMax),
            ListWindow(total = 9_000, offset = 0, loaded = 0).requestFor(first = 0, last = 11),
        )
    }

    @Test
    fun `scrolling near the edge asks for a window centred on what is seen`() {
        val window = ListWindow(total = 9_000, offset = 0, loaded = rowsMax)
        assertNull(window.requestFor(first = 100, last = 112))
        assertEquals(
            WindowRequest(offset = 78, limit = rowsMax),
            window.requestFor(first = 200, last = 212),
        )
    }

    @Test
    fun `every row of a long list is served by the window its request brings`() {
        val total = 9_000
        for (first in 0 until total step 7) {
            val last = minOf(first + 12, total - 1)
            val asked =
                ListWindow(total, offset = 0, loaded = 0).requestFor(first, last)
                    ?: error("nothing asked at $first")
            val answered = ListWindow(total, asked.offset, minOf(asked.limit, total - asked.offset))
            assertNull("row $first asks again", answered.requestFor(first, last))
        }
    }

    @Test
    fun `an index outside the window has no row`() {
        val window = ListWindow(total = 900, offset = 300, loaded = 10)
        assertNull(window.rowAt(299))
        assertEquals(0, window.rowAt(300))
        assertEquals(9, window.rowAt(309))
        assertNull(window.rowAt(310))
    }

    @Test
    fun `a window cannot lie outside its list`() {
        assertThrows(IllegalArgumentException::class.java) {
            ListWindow(total = 5, offset = 3, loaded = 3)
        }
    }
}
