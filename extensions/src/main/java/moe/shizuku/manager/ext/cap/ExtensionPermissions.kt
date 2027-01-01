package moe.shizuku.manager.ext.cap

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import moe.shizuku.manager.ext.manifest.ExtensionId

/** Decision returned by the runtime permission prompt for a sensitive extension capability. */
sealed interface ExtensionGrant {
    data object Permanent : ExtensionGrant

    data class Timed(val expiresAtMs: Long) : ExtensionGrant

    data object Once : ExtensionGrant

    data object Denied : ExtensionGrant
}

/**
 * What the server that an extension acts through can do. Being allowed one is not being allowed the
 * other.
 */
enum class PermissionLevel(internal val keyPrefix: String) {
    ADB(""),

    /** No extension's id has a slash in it. */
    ROOT("root/"),
}

/** Persists per-extension runtime grants for elevated and high-risk capabilities. */
class ExtensionPermissions(
    private val prefs: SharedPreferences,
    /** That of the server that runs now, for which every question is unless it names another. */
    val serverLevel: () -> PermissionLevel = { PermissionLevel.ADB },
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context,
        serverLevel: () -> PermissionLevel,
    ) : this(
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        serverLevel,
    )

    /** Held here, as the preferences hold theirs weakly. */
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null

    /**
     * Has [changed] called, on the main thread, whenever something was allowed or taken away,
     * whoever did it.
     */
    fun onChange(changed: () -> Unit) {
        val next = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> changed() }
        listener?.let(prefs::unregisterOnSharedPreferenceChangeListener)
        listener = next
        prefs.registerOnSharedPreferenceChangeListener(next)
    }

    fun check(
        extensionId: ExtensionId,
        capability: Capability,
        level: PermissionLevel = serverLevel(),
    ): Boolean {
        if (capability.risk == RiskLevel.STANDARD) return true
        val key = keyFor(extensionId, capability, level)
        val raw = prefs.getString(key, null) ?: return false
        return when {
            raw == PERMANENT -> true
            raw.startsWith(UNTIL_PREFIX) -> {
                // One that ended stays until the next answer: removing it here could take a newer
                // one.
                val expiresAtMs = raw.removePrefix(UNTIL_PREFIX).toLongOrNull()
                expiresAtMs != null && expiresAtMs > clockMs()
            }
            else -> false
        }
    }

    /**
     * Root can do all that ADB can: allowing root for good allows ADB, and taking ADB away takes
     * root away.
     */
    fun record(
        extensionId: ExtensionId,
        capability: Capability,
        grant: ExtensionGrant,
        level: PermissionLevel = serverLevel(),
    ) {
        val key = keyFor(extensionId, capability, level)
        when (grant) {
            ExtensionGrant.Permanent ->
                prefs.edit {
                    putString(key, PERMANENT)
                    putString(keyFor(extensionId, capability, PermissionLevel.ADB), PERMANENT)
                }
            is ExtensionGrant.Timed ->
                prefs.edit { putString(key, "$UNTIL_PREFIX${grant.expiresAtMs}") }
            ExtensionGrant.Once -> Unit
            ExtensionGrant.Denied -> revoke(extensionId, capability, level)
        }
    }

    fun listGrants(
        extensionId: ExtensionId,
        level: PermissionLevel = serverLevel(),
    ): Map<Capability, ExtensionGrant> {
        val prefix = keyPrefix(extensionId, level)
        val now = clockMs()
        val result = linkedMapOf<Capability, ExtensionGrant>()
        prefs.all.forEach { (key, value) ->
            if (!key.startsWith(prefix)) return@forEach
            val cap = Capability.fromId(key.removePrefix(prefix)) ?: return@forEach
            val raw = value as? String ?: return@forEach
            when {
                raw == PERMANENT -> result[cap] = ExtensionGrant.Permanent
                raw.startsWith(UNTIL_PREFIX) -> {
                    val expiresAtMs = raw.removePrefix(UNTIL_PREFIX).toLongOrNull()
                    if (expiresAtMs != null && expiresAtMs > now) {
                        result[cap] = ExtensionGrant.Timed(expiresAtMs)
                    }
                }
            }
        }
        return result
    }

    fun revoke(
        extensionId: ExtensionId,
        capability: Capability,
        level: PermissionLevel = serverLevel(),
    ) {
        prefs.edit {
            remove(keyFor(extensionId, capability, PermissionLevel.ROOT))
            if (level == PermissionLevel.ADB) remove(keyFor(extensionId, capability, level))
        }
    }

    fun revokeAll(extensionId: ExtensionId) {
        val prefixes = PermissionLevel.entries.map { keyPrefix(extensionId, it) }
        val keys = prefs.all.keys.filter { key -> prefixes.any(key::startsWith) }
        if (keys.isEmpty()) return
        prefs.edit { keys.forEach(::remove) }
    }

    /**
     * Gives [new] what the user allowed [old], the longest where several had the same permission.
     */
    fun replace(old: List<ExtensionId>, new: ExtensionId) {
        PermissionLevel.entries.forEach { level -> replaceAt(level, old, new) }
        old.forEach(::revokeAll)
    }

    private fun replaceAt(level: PermissionLevel, old: List<ExtensionId>, new: ExtensionId) {
        val moving = old.map { listGrants(it, level) }.filter { it.isNotEmpty() }
        if (moving.isEmpty()) return
        val allowed = moving + listGrants(new, level)
        val longest =
            allowed
                .flatMap { it.entries }
                .groupBy({ it.key }, { it.value })
                .mapValues { (_, grants) -> grants.maxBy(::expiresAtMs) }
        longest.forEach { (capability, grant) -> record(new, capability, grant, level) }
    }

    private fun expiresAtMs(grant: ExtensionGrant): Long =
        when (grant) {
            ExtensionGrant.Permanent -> Long.MAX_VALUE
            is ExtensionGrant.Timed -> grant.expiresAtMs
            ExtensionGrant.Once,
            ExtensionGrant.Denied -> 0
        }

    private fun keyFor(
        extensionId: ExtensionId,
        capability: Capability,
        level: PermissionLevel,
    ): String = keyPrefix(extensionId, level) + capability.id

    private fun keyPrefix(extensionId: ExtensionId, level: PermissionLevel): String =
        "${level.keyPrefix}${extensionId.value}:"

    companion object {
        private const val PREFS_NAME = "ext_permissions"
        private const val PERMANENT = "permanent"
        private const val UNTIL_PREFIX = "until:"
        const val FIVE_MINUTES_MS = 5L * 60L * 1000L
    }
}
