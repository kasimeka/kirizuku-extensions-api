package moe.shizuku.manager.ext.api

/**
 * The lists that an extension is in the middle of reading page by page, so that they are made once
 * and their pages fit together: the last [KEPT_MAX] of them, each until its last page was read.
 */
class KeptLists {
    private val kept = LinkedHashMap<String, List<*>>()

    /** The first page starts over. [name] stands for the one [T] that is read under it. */
    @Suppress("UNCHECKED_CAST")
    fun <T> read(name: String, request: PageRequest, make: () -> List<T>): List<T> {
        val known = if (request.offset == 0) null else synchronized(this) { kept[name] } as List<T>?
        val list = known ?: make()
        synchronized(this) {
            kept.remove(name)
            if (request.offset + request.limit < list.size) kept[name] = list
            while (kept.size > KEPT_MAX) kept.remove(kept.keys.first())
        }
        return list
    }

    companion object {
        const val KEPT_MAX = 4
    }
}
