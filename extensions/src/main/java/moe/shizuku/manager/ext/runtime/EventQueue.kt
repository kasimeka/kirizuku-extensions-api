package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Of these only the newest matters: each says how something is, not that something happened. */
private val STATE_EVENTS = setOf("change", "window", "resume")

/**
 * What the user did while the extension was busy. It takes all of it in at once and is drawn once.
 */
internal class EventQueue(private val sizeMax: Int = SIZE_MAX) {
    private val events = ArrayDeque<LuaValue>(sizeMax)

    /** False when nobody comes for the queue yet, so that [event] has to send for someone. */
    fun add(event: LuaValue): Boolean {
        val wasWaiting = events.isNotEmpty()
        val last = events.lastOrNull()
        if (last != null && isNewerState(event, last)) events.removeLast()
        if (events.size == sizeMax) events.removeFirst()
        events.addLast(event)
        return wasWaiting
    }

    fun takeAll(): List<LuaValue> = events.toList().also { events.clear() }

    private fun isNewerState(event: LuaValue, before: LuaValue): Boolean {
        val (newer, older) = listOf(event, before).map { it.asMapOrNull().orEmpty() }
        return newer["type"].asStrOrNull() in STATE_EVENTS &&
            newer["type"] == older["type"] &&
            newer["id"] == older["id"]
    }

    companion object {
        const val SIZE_MAX = 32
    }
}
