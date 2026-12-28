package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** Of these only the newest matters: each says how something is, not that something happened. */
private val STATE_EVENTS = setOf("change", "window", "resume")

/** Of these the screen can send as many as it likes, or gets another one soon. */
private val REPLACEABLE_EVENTS = setOf("window", "resume")

/**
 * Who caused an event: what the extension draws, or does in its hooks, can cause some by itself.
 */
internal enum class Cause {
    TOUCH,
    LAYOUT,
    NEWS,
}

internal data class UiEvent(val value: LuaValue, val cause: Cause) {
    private val fields = value.asMapOrNull().orEmpty()
    private val type = fields["type"].asStrOrNull()

    val isReplaceable: Boolean
        get() = type in REPLACEABLE_EVENTS

    fun replaces(older: UiEvent): Boolean =
        type in STATE_EVENTS && type == older.type && fields["id"] == older.fields["id"]
}

/**
 * What the user did while the extension was busy. It takes all of it in at once and is drawn once.
 */
internal class EventQueue(private val sizeMax: Int = SIZE_MAX) {
    private val events = ArrayDeque<UiEvent>(sizeMax)

    enum class Added {
        /** Nobody comes for it yet, so the caller has to send for someone. */
        SENDS,
        WAITS,
        /** The user pressed more than the extension takes in. */
        REFUSED,
    }

    val hasTouch: Boolean
        get() = events.any { it.cause == Cause.TOUCH }

    fun add(event: UiEvent): Added {
        val sends = events.isEmpty() || (event.cause == Cause.TOUCH && !hasTouch)
        if (events.lastOrNull()?.let(event::replaces) == true) events.removeLast()
        if (events.size == sizeMax && !makeRoom(event)) return Added.REFUSED
        events.addLast(event)
        return if (sends) Added.SENDS else Added.WAITS
    }

    fun takeAll(): List<UiEvent> = events.toList().also { events.clear() }

    /** By what a later event makes void, or else by what comes again. */
    private fun makeRoom(event: UiEvent): Boolean {
        val later = events + event
        val void =
            events.indices.firstOrNull { index ->
                later.drop(index + 1).any { it.replaces(events[index]) }
            }
        val index = void ?: events.indexOfFirst { it.isReplaceable }
        if (index >= 0) events.removeAt(index)
        return index >= 0
    }

    companion object {
        const val SIZE_MAX = 32
    }
}
