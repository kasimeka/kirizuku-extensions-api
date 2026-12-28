package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.ext.cap.Capability

@JvmInline
value class ExtensionId private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("^[a-z0-9][a-z0-9_-]{0,47}$")

        fun parse(raw: String): ExtensionId? = if (PATTERN.matches(raw)) ExtensionId(raw) else null
    }
}

data class ExtensionHooks(
    val isSupported: Boolean = false,
    val isActive: Boolean = false,
    val switch: Boolean = false,
    /** Which of them run `on_server_changed`; no other starts the extension's code. */
    val onServerChanged: Set<ServerEvent> = emptySet(),
    val onShortcut: Boolean = false,
    val onAppChanged: Boolean = false,
    val onSettingChanged: Boolean = false,
)

data class ExtensionManifest(
    val id: ExtensionId,
    val name: String,
    val version: String,
    val description: String,
    val icon: String,
    val minSdk: Int,
    val entry: String,
    val capabilities: Set<Capability>,
    val hooks: ExtensionHooks,
    /** Where its updates come from; null for one that gets none. */
    val repo: RepoName? = null,
    val hasUi: Boolean = true,
    val defaultInstalled: Boolean = true,
    /** Null for an extension that is only seen inside the app. */
    val app: ExtensionApp? = null,
    /** The apps that [Capability.FOREGROUND] is for; empty without it. */
    val watchedApps: Set<PackageName> = emptySet(),
    /** The settings that [Capability.SETTINGS] is for; empty without it. */
    val settings: Map<AndroidSetting, ListedUse> = emptyMap(),
    /** The services that [Capability.ACCESSIBILITY] is for; empty without it. */
    val accessibilityServices: Map<AccessibilityServiceId, ListedUse> = emptyMap(),
    /** [name] and [description] in other languages, by language tag. */
    val translations: Map<String, ManifestText> = emptyMap(),
) {
    /** Named and described in the closest of [languages]. */
    fun inFirstOf(languages: List<String>): ExtensionManifest =
        ManifestText.choose(languages, ManifestText(name, description), translations).let {
            copy(name = it.name, description = it.description)
        }

    /** Whether the user, who agreed to [other], has to be asked before this one takes its place. */
    fun asksForMoreThan(other: ExtensionManifest): Boolean =
        !other.capabilities.containsAll(capabilities) ||
            !other.watchedApps.containsAll(watchedApps) ||
            settings.asksForMoreThan(other.settings) ||
            accessibilityServices.asksForMoreThan(other.accessibilityServices)

    companion object {
        /** The one extension API this app runs. */
        const val CURRENT_API_VERSION: Int = 6
        const val DEFAULT_ENTRY: String = "init.lua"
        const val DEFAULT_ICON: String = "outlined.extension"
    }
}
