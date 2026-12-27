package moe.shizuku.manager.ext.api

import org.junit.Assert.assertEquals
import org.junit.Test

class KeptListsTest {
    private val lists = KeptLists()
    private var made = 0

    private fun read(offset: Int, name: String = "a") =
        lists.read(name, PageRequest(offset, limit = 2)) {
            made++
            listOf(made, made, made, made)
        }

    private fun checkMade(expected: Int, vararg offsets: Int) {
        offsets.forEach { read(it) }
        assertEquals(expected, made)
    }

    @Test fun `the pages of a list are of one making`() = checkMade(1, 0, 2)

    @Test fun `the first page starts over`() = checkMade(2, 0, 0)

    @Test fun `a list that was read to its end is not kept`() = checkMade(2, 0, 2, 2)

    @Test
    fun `only the last few are kept`() {
        read(0)
        repeat(KeptLists.KEPT_MAX) { read(0, name = "b$it") }
        val before = made
        read(2)
        assertEquals(before + 1, made)
    }
}
