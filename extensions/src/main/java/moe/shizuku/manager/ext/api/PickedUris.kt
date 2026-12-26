package moe.shizuku.manager.ext.api

/**
 * The documents that the user picked in one session of an extension, the newest [PICKED_MAX] of
 * them.
 */
class PickedUris {
    private val uris = LinkedHashSet<String>()

    @Synchronized
    fun add(picked: Collection<String>) {
        uris.removeAll(picked.toSet())
        uris.addAll(picked)
        while (uris.size > PICKED_MAX) uris.remove(uris.first())
    }

    @Synchronized operator fun contains(uri: String): Boolean = uri in uris

    companion object {
        const val PICKED_MAX = 256
    }
}
