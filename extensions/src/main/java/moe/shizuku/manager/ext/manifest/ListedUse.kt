package moe.shizuku.manager.ext.manifest

/**
 * What an extension does with a thing that its manifest lists, such as a setting; the lesser first.
 */
enum class ListedUse(val wire: String) {
    READ("read"),
    /** Reads it too. */
    CHANGE("change");

    companion object {
        fun of(wire: String?): ListedUse? = entries.firstOrNull { it.wire == wire }
    }
}

/** Whether something is listed that [agreed] does not list, or is changed that it only reads. */
internal fun <T> Map<T, ListedUse>.asksForMoreThan(agreed: Map<T, ListedUse>): Boolean =
    any { (thing, use) ->
        agreed[thing].let { it == null || it < use }
    }
