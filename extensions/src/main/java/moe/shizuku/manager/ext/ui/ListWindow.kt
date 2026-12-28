package moe.shizuku.manager.ext.ui

/** Rows [offset] until [offset] + [limit] of a list, asked of the extension that owns it. */
data class WindowRequest(val offset: Int, val limit: Int)

/**
 * Whether the user scrolled to the rows, or the list came to need them by what it was given to
 * show.
 */
enum class WindowCause {
    SCROLL,
    LAYOUT,
}

/** The part of a list of [total] rows that an extension has handed over. */
data class ListWindow(val total: Int, val offset: Int, val loaded: Int) {
    init {
        require(offset >= 0 && loaded >= 0 && offset + loaded <= total) {
            "window outside its list: $this"
        }
    }

    /**
     * The index in the window's rows of the list's row [index], or null while that row is not
     * loaded.
     */
    fun rowAt(index: Int): Int? = (index - offset).takeIf { it in 0 until loaded }

    /**
     * The window to ask for while rows [first]..[last] are on screen, or null when this one still
     * serves.
     */
    fun requestFor(first: Int, last: Int): WindowRequest? {
        val from = (first - ROWS_AHEAD).coerceAtLeast(0)
        val until = (last + 1 + ROWS_AHEAD).coerceAtMost(total)
        if (until <= from || (offset <= from && offset + loaded >= until)) return null
        val centred = (first + last) / 2 - ROWS_MAX / 2
        val next = centred.coerceIn(0, (total - ROWS_MAX).coerceAtLeast(0))
        val full = minOf(ROWS_MAX, total - next)
        return if (next == offset && loaded == full) null
        else WindowRequest(offset = next, limit = ROWS_MAX)
    }

    companion object {
        const val ROWS_MAX: Int = 256
        const val ROWS_AHEAD: Int = 64
    }
}
