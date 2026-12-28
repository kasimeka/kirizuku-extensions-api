package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EventQueueTest {
    private fun click(id: String) =
        LuaValue.map("type" to LuaValue.of("click"), "id" to LuaValue.of(id))

    private fun change(id: String, value: String) =
        LuaValue.map(
            "type" to LuaValue.of("change"),
            "id" to LuaValue.of(id),
            "value" to LuaValue.of(value),
        )

    private fun taken(vararg events: LuaValue): List<LuaValue> =
        EventQueue(sizeMax = 3)
            .apply {
                events.forEach {
                    val _ = add(it)
                }
            }
            .takeAll()

    @Test
    fun `of a value that keeps changing only the last is told`() {
        assertEquals(
            listOf(change("a", "3")),
            taken(change("a", "1"), change("a", "2"), change("a", "3")),
        )
        assertEquals(
            listOf(change("a", "1"), change("b", "2"), change("a", "3")),
            taken(change("a", "1"), change("b", "2"), change("a", "3")),
        )
    }

    @Test
    fun `each press counts`() {
        assertEquals(listOf(click("a"), click("a")), taken(click("a"), click("a")))
    }

    @Test
    fun `a full queue drops its oldest`() {
        assertEquals(
            listOf(click("b"), click("c"), click("d")),
            taken(*"abcd".map { click("$it") }.toTypedArray()),
        )
    }

    @Test
    fun `only the first event sends for someone`() {
        val queue = EventQueue()
        assertFalse(queue.add(click("a")))
        assertTrue(queue.add(click("b")))
        assertEquals(2, queue.takeAll().size)
        assertFalse(queue.add(click("c")))
    }
}
