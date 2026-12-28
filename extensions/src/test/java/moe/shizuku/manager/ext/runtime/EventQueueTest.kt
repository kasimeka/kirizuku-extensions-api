package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.runtime.EventQueue.Added
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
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

    private val window = LuaValue.map("type" to LuaValue.of("window"), "id" to LuaValue.of("list"))

    private fun EventQueue.addAll(events: List<LuaValue>, cause: Cause = Cause.TOUCH) = events.map {
        add(UiEvent(it, cause))
    }

    private fun taken(vararg events: LuaValue): List<LuaValue> =
        EventQueue(sizeMax = 3)
            .apply {
                val _ = addAll(events.toList())
            }
            .takeAll()
            .map { it.value }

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
    fun `a full queue gives up what a later event makes void, then what comes again`() {
        assertEquals(
            listOf(click("a"), change("b", "2"), click("c")),
            taken(change("b", "1"), click("a"), change("b", "2"), click("c")),
        )
        assertEquals(
            listOf(click("a"), click("b"), click("c")),
            taken(click("a"), window, click("b"), click("c")),
        )
    }

    @Test
    fun `a press that a full queue has no room for is refused, and the earlier ones stay`() {
        val queue = EventQueue(sizeMax = 2)
        assertEquals(Added.REFUSED, queue.addAll("abc".map { click("$it") }).last())
        assertEquals(listOf(click("a"), click("b")), queue.takeAll().map { it.value })
    }

    @Test
    fun `only the first event sends for someone, and the first touch after others`() {
        val queue = EventQueue()
        assertEquals(listOf(Added.SENDS), queue.addAll(listOf(window), Cause.LAYOUT))
        assertEquals(
            listOf(Added.SENDS, Added.WAITS),
            queue.addAll(listOf(click("a"), click("b"))),
        )
        assertEquals(3, queue.takeAll().size)
        assertEquals(listOf(Added.SENDS), queue.addAll(listOf(click("c"))))
    }
}
