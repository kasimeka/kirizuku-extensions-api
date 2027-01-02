package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.VmLimits
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

sealed interface ManifestResult {
    data class Ok(val manifest: ExtensionManifest) : ManifestResult

    data class Err(val reason: String) : ManifestResult
}

/**
 * Loads and validates `manifest.lua` in an isolated 256 KB / 50k-instruction zero-capability VM.
 */
object ManifestLoader {

    private const val VERSION_LEN_MAX = 32
    private const val CAPS_MAX = 32

    /** As many as someone can be expected to read before agreeing. */
    private const val WATCHED_APPS_MAX = 64
    private const val LISTED_MAX = 64
    private const val DEFAULT_MIN_SDK = 24

    fun load(source: String): ManifestResult {
        val wrapped =
            """
            function __kiri_manifest()
              local m = (function()
            $source
              end)()
              if type(m) == 'table' and type(m.manifest) == 'table' then return m.manifest end
              return m
            end
            """
                .trimIndent()
        LuaVm(VmLimits.MANIFEST).use { vm ->
            when (val loaded = vm.loadChunk("manifest.lua", wrapped)) {
                is LuaResult.Err -> return ManifestResult.Err(loaded.error.message)
                is LuaResult.Ok -> Unit
            }
            val value =
                when (val called = vm.call("__kiri_manifest")) {
                    is LuaResult.Err -> return ManifestResult.Err(called.error.message)
                    is LuaResult.Ok -> called.value
                }
            return parse(value)
        }
    }

    fun parse(value: LuaValue): ManifestResult {
        val map = value.asMapOrNull() ?: return ManifestResult.Err("manifest must return a table")

        val rawId = map["id"].asStrOrNull() ?: return ManifestResult.Err("manifest.id is required")
        val id =
            ExtensionId.parse(rawId) ?: return ManifestResult.Err("invalid manifest.id: $rawId")

        val name =
            ManifestText.nameOf(map["name"])
                ?: return ManifestResult.Err(
                    "manifest.name must be 1..${ManifestText.NAME_LEN_MAX} characters"
                )

        if (HostName.isTakenBy(name))
            return ManifestResult.Err("manifest.name: '$name' is the name of the app itself")

        val version = map["version"].asStrOrNull()?.trim().orEmpty()
        if (version.isEmpty() || version.length > VERSION_LEN_MAX) {
            return ManifestResult.Err("manifest.version must be 1..$VERSION_LEN_MAX characters")
        }

        val api = map["api"].asIntOrNull() ?: return ManifestResult.Err("manifest.api is required")
        if (api != ExtensionManifest.CURRENT_API_VERSION) {
            return ManifestResult.Err(
                "manifest.api is $api, and this app runs extensions of api ${ExtensionManifest.CURRENT_API_VERSION}"
            )
        }

        val description =
            map["description"].asStrOrNull()?.trim().orEmpty().take(ManifestText.DESC_LEN_MAX)
        val introduction =
            ManifestText.introductionOf(map["introduction"])
                ?: return ManifestResult.Err("manifest.introduction must be a few short lines")
        val channels =
            ExtensionChannel.parseAll(map["channels"])
                ?: return ManifestResult.Err(
                    "manifest.channels must be 1 to ${ExtensionChannel.CHANNELS_MAX} of { id, name, urgency }"
                )
        val usual =
            ManifestText(name, description, introduction, channels.associate { it.id to it.name })
        val translations =
            when (val parsed = ManifestText.parseAll(map["translations"], usual)) {
                is ManifestText.Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is ManifestText.Parsed.Ok -> parsed.translations
            }
        val icon =
            map["icon"].asStrOrNull()?.trim().takeUnless { it.isNullOrEmpty() }
                ?: ExtensionManifest.DEFAULT_ICON
        val minSdk = map["min_sdk"].asIntOrNull() ?: DEFAULT_MIN_SDK
        if (minSdk < 1) return ManifestResult.Err("invalid manifest.min_sdk: $minSdk")

        val entry =
            map["entry"].asStrOrNull()?.trim().takeUnless { it.isNullOrEmpty() }
                ?: ExtensionManifest.DEFAULT_ENTRY
        if (!isSafeRelativePath(entry)) {
            return ManifestResult.Err("unsafe manifest.entry: $entry")
        }

        val rawRepo = map["repo"]?.takeIf { it !is LuaValue.Nil }
        val repo = rawRepo.asStrOrNull()?.let(RepoName::parse)
        if (rawRepo != null && repo == null) {
            return ManifestResult.Err("manifest.repo must be a GitHub repository, as 'owner/name'")
        }

        val capabilities = parseCapabilities(map["capabilities"])
        val parsedCaps =
            when (capabilities) {
                is Parsed.Err -> return ManifestResult.Err(capabilities.reason)
                is Parsed.Ok -> capabilities.value
            }

        val hasUi = map["has_ui"].asBoolOrNull() ?: true
        val defaultInstalled = map["default_installed"].asBoolOrNull() ?: true
        val hooksMap = map["hooks"].asMapOrNull().orEmpty()
        if (hooksMap["on_server_start"] != null) {
            return ManifestResult.Err(
                "manifest.hooks.on_server_start is gone: use on_server_changed = { 'started' }"
            )
        }
        val serverEvents =
            when (val parsed = parseServerEvents(hooksMap["on_server_changed"])) {
                is Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is Parsed.Ok -> parsed.value
            }
        if (serverEvents.isNotEmpty() != (Capability.SERVER_EVENTS in parsedCaps)) {
            return ManifestResult.Err(
                "manifest.hooks.on_server_changed and the capability '${Capability.SERVER_EVENTS.id}' need each other"
            )
        }
        val hooks =
            ExtensionHooks(
                isSupported = hooksMap["is_supported"].asBoolOrNull() == true,
                isActive = hooksMap["is_active"].asBoolOrNull() == true,
                switch = hooksMap["switch"].asBoolOrNull() == true,
                onServerChanged = serverEvents,
                onShortcut = hooksMap["on_shortcut"].asBoolOrNull() == true,
                onAppChanged = hooksMap["on_app_changed"].asBoolOrNull() == true,
                onSettingChanged = hooksMap["on_setting_changed"].asBoolOrNull() == true,
                onFirstAccess = hooksMap["on_first_access"].asBoolOrNull() == true,
                onNotificationAction = hooksMap["on_notification_action"].asBoolOrNull() == true,
            )

        if (channels.isNotEmpty() && Capability.NOTIFICATIONS !in parsedCaps) {
            return ManifestResult.Err(
                "manifest.channels needs the capability '${Capability.NOTIFICATIONS.id}'"
            )
        }

        val app =
            when (
                val parsed =
                    map["app"]?.takeIf { it !is LuaValue.Nil }?.let { ExtensionApp.parse(it, icon) }
            ) {
                null -> null
                is ExtensionApp.Companion.Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is ExtensionApp.Companion.Parsed.Ok -> parsed.app
            }
        if (app != null && Capability.APP !in parsedCaps) {
            return ManifestResult.Err("manifest.app needs the capability '${Capability.APP.id}'")
        }

        val watchedApps =
            when (val parsed = parseWatchedApps(map["watch_apps"])) {
                is Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is Parsed.Ok -> parsed.value
            }
        if (watchedApps.isNotEmpty() != (Capability.FOREGROUND in parsedCaps)) {
            return ManifestResult.Err(
                "manifest.watch_apps and the capability '${Capability.FOREGROUND.id}' need each other"
            )
        }

        val settings =
            when (
                val parsed =
                    parseListed(
                        map["settings"],
                        "manifest.settings",
                        "table/name",
                        AndroidSetting::parse,
                        mayChange = { !it.isProtected },
                    )
            ) {
                is Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is Parsed.Ok -> parsed.value
            }
        if (settings.isNotEmpty() != (Capability.SETTINGS in parsedCaps)) {
            return ManifestResult.Err(
                "manifest.settings and the capability '${Capability.SETTINGS.id}' need each other"
            )
        }

        val accessibilityServices =
            when (
                val parsed =
                    parseListed(
                        map["accessibility"],
                        "manifest.accessibility",
                        "package/class",
                        AccessibilityServiceId::parse,
                    )
            ) {
                is Parsed.Err -> return ManifestResult.Err(parsed.reason)
                is Parsed.Ok -> parsed.value
            }
        if (accessibilityServices.isNotEmpty() != (Capability.ACCESSIBILITY in parsedCaps)) {
            return ManifestResult.Err(
                "manifest.accessibility and the capability '${Capability.ACCESSIBILITY.id}' need each other"
            )
        }

        return ManifestResult.Ok(
            ExtensionManifest(
                id = id,
                name = name,
                version = version,
                description = description,
                icon = icon,
                minSdk = minSdk,
                entry = entry,
                capabilities = parsedCaps,
                hooks = hooks,
                repo = repo,
                hasUi = hasUi,
                defaultInstalled = defaultInstalled,
                app = app,
                watchedApps = watchedApps,
                settings = settings,
                accessibilityServices = accessibilityServices,
                introduction = introduction,
                channels = channels,
                translations = translations,
            )
        )
    }

    private sealed interface Parsed<out T> {
        data class Ok<T>(val value: T) : Parsed<T>

        data class Err(val reason: String) : Parsed<Nothing>
    }

    private fun parseServerEvents(raw: LuaValue?): Parsed<Set<ServerEvent>> {
        if (raw == null) return Parsed.Ok(emptySet())
        val events = raw.asArrayOrNull()?.map { it.asStrOrNull()?.let(ServerEvent::of) }
        if (events.isNullOrEmpty() || null in events) {
            return Parsed.Err(
                "manifest.hooks.on_server_changed must list events: ${ServerEvent.entries.joinToString { it.wire }}"
            )
        }
        return Parsed.Ok(events.filterNotNull().toSet())
    }

    /** A table of things and what is done with each, as `["system/font_scale"] = "read"`. */
    private fun <T : Comparable<T>> parseListed(
        raw: LuaValue?,
        field: String,
        kind: String,
        read: (String) -> T?,
        mayChange: (T) -> Boolean = { true },
    ): Parsed<Map<T, ListedUse>> {
        if (raw == null || raw is LuaValue.Nil) return Parsed.Ok(emptyMap())
        val items = raw.asMapOrNull()
        if (items == null || items.size !in 1..LISTED_MAX) {
            return Parsed.Err("$field must be 1 to $LISTED_MAX of ['$kind'] = 'read' or 'change'")
        }
        val listed = items.map { (key, value) ->
            val thing = read(key) ?: return Parsed.Err("$field: '$key' is no '$kind'")
            val use =
                ListedUse.of(value.asStrOrNull())
                    ?: return Parsed.Err("$field: '$key' must be 'read' or 'change'")
            if (use == ListedUse.CHANGE && !mayChange(thing)) {
                return Parsed.Err("$field: no extension may change '$key'")
            }
            thing to use
        }
        return Parsed.Ok(listed.toMap().toSortedMap())
    }

    private fun parseWatchedApps(raw: LuaValue?): Parsed<Set<PackageName>> {
        if (raw == null || raw is LuaValue.Nil) return Parsed.Ok(emptySet())
        val items = raw.asArrayOrNull()
        if (items == null || items.size !in 1..WATCHED_APPS_MAX) {
            return Parsed.Err("manifest.watch_apps must be 1 to $WATCHED_APPS_MAX package names")
        }
        val apps = items.map { item ->
            item.asStrOrNull()?.let(PackageName::parse)
                ?: return Parsed.Err("manifest.watch_apps has something else than a package name")
        }
        return Parsed.Ok(apps.toSet())
    }

    private fun parseCapabilities(raw: LuaValue?): Parsed<Set<Capability>> {
        if (raw == null || raw is LuaValue.Nil) return Parsed.Ok(emptySet())
        val items =
            raw.asArrayOrNull() ?: return Parsed.Err("manifest.capabilities must be an array")
        if (items.size > CAPS_MAX)
            return Parsed.Err("manifest.capabilities exceeds $CAPS_MAX entries")
        val out = LinkedHashSet<Capability>(items.size)
        for (item in items) {
            val id = item.asStrOrNull() ?: return Parsed.Err("capability id must be a string")
            val cap = Capability.fromId(id) ?: return Parsed.Err("unknown capability: $id")
            out.add(cap)
        }
        return Parsed.Ok(out)
    }

    internal fun isSafeRelativePath(path: String): Boolean {
        if (path.startsWith("/") || path.contains("\\") || path.contains('\u0000')) return false
        return path.split('/').none { it.isEmpty() || it == "." || it == ".." }
    }
}
