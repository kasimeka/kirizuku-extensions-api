package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.api.PackageName

/** An accessibility service of an app, written `package/class` with the whole name of the class. */
@ConsistentCopyVisibility
data class AccessibilityServiceId
private constructor(val packageName: PackageName, private val className: String) :
    Comparable<AccessibilityServiceId> {
    override fun toString(): String = "${packageName.value}/$className"

    override fun compareTo(other: AccessibilityServiceId): Int =
        toString().compareTo(other.toString())

    companion object {
        private const val CLASS_LENGTH_MAX = 512
        private val CLASS = Regex("\\.?[\\w$]+(\\.[\\w$]+)*")

        /** Also with a class that starts with a dot, and is then in the package. */
        fun parse(raw: String): AccessibilityServiceId? {
            val packageName = PackageName.parse(raw.substringBefore('/')) ?: return null
            val named = raw.substringAfter('/', missingDelimiterValue = "")
            if (named.length > CLASS_LENGTH_MAX || !CLASS.matches(named)) return null
            return AccessibilityServiceId(
                packageName,
                if (named.startsWith('.')) packageName.value + named else named,
            )
        }
    }
}
