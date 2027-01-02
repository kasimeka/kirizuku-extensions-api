package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.RiskLevel

/** One public Lua function, `kiri.<namespace>.<name>`. */
data class ApiMethod(
    val namespace: String,
    val name: String,
    val capability: Capability,
    val gate: Gate,
    /** Whether `kiri.follow` takes it. */
    val isFollowed: Boolean = false,
    /** Answered from memory, so that a screen may ask while it handles an event or draws. */
    val isInstant: Boolean = false,
    /** Other capabilities that open it. */
    val alternatives: List<Capability> = emptyList(),
    /** What more than one capability means for a call. */
    val needs: Needs = Needs.ANY,
) {
    enum class Needs {
        /** Each of them is as good as the others. */
        ANY,
        /** The call's arguments say which of them it needs, maybe all: the host tells. */
        BY_ARGUMENTS,
    }

    enum class Gate {
        /** The manifest's declaration is enough. */
        DECLARED,
        /** The user is asked too, once per grant. */
        PROMPTED,
    }

    init {
        require(gate == Gate.DECLARED || capability.risk != RiskLevel.STANDARD) {
            "$path cannot prompt: '${capability.id}' has the standard risk"
        }
        require(gate == Gate.DECLARED || alternatives.isEmpty() || needs == Needs.BY_ARGUMENTS) {
            "$path must ask for one capability"
        }
        require(needs == Needs.ANY || alternatives.isNotEmpty()) {
            "$path has one capability, whatever its arguments"
        }
    }

    val path: String
        get() = "$namespace.$name"

    fun isOpenTo(declared: Set<Capability>): Boolean =
        capability in declared || alternatives.any { it in declared }
}

/**
 * Every public function there is, with what it needs. The registry enforces it, the prelude builds
 * its functions from it, and the test runner refuses calls that are not in it.
 */
object ApiContract {
    /**
     * The slice under which a public call crosses the Lua boundary; its method is an
     * [ApiMethod.path].
     */
    const val SLICE = "api"

    val methods: Map<String, ApiMethod> =
        listOf(
                namespace("access", Capability.ACCESS_LOG) {
                    declared("status", "stop", "clear")
                    prompted("start", "read", "uses", "visits", "apps")
                },
                namespace("accessibility", Capability.ACCESSIBILITY) {
                    declaredByAny(
                        listOf(
                            Capability.ACCESSIBILITY_ANY_READ,
                            Capability.ACCESSIBILITY_ANY_WRITE,
                        ),
                        "services",
                        "kept_on",
                    )
                    declaredByAny(listOf(Capability.ACCESSIBILITY_ANY_WRITE), "stop_keeping_on")
                    prompted("get", "set_enabled", "keep_on")
                },
                namespace("accessibility", Capability.ACCESSIBILITY_ANY_READ) {
                    prompted("get_any")
                },
                namespace("accessibility", Capability.ACCESSIBILITY_ANY_WRITE) {
                    prompted("set_any_enabled", "keep_any_on")
                },
                namespace("activities", Capability.ACTIVITIES) {
                    declared("apps", "list", "favorites", "toggle_favorite", "remove_favorite")
                    declared("flags", "parse_uri", "targets")
                    prompted("launch", "start", "broadcast")
                },
                namespace("apks", Capability.MERGESPLITS) {
                    declared("open", "merge", "cancel")
                    followed("job")
                },
                namespace("app", Capability.APP) {
                    declared("status", "opened")
                    instant("opened")
                    prompted("add", "remove")
                },
                namespace("app_log", Capability.LOGCAT) {
                    declared("entries", "json", "export", "share", "clear")
                    prompted("collect")
                },
                namespace("appops", Capability.APPOPS) {
                    declared("modes", "denied")
                    prompted("set_mode", "set_modes", "set_blocked")
                },
                namespace("apps", Capability.APPS_READ) {
                    declared("installed", "copies", "launchable", "background", "open_settings")
                },
                namespace("apps", Capability.APPS_MANAGE) {
                    val others = listOf(Capability.APPS_MANAGE_KIRIZUKU)
                    byArguments(
                        others,
                        ApiMethod.Gate.PROMPTED,
                        "set_frozen",
                        "set_background_limit",
                        "set_battery_exempt",
                        "restore",
                    )
                    byArguments(others, ApiMethod.Gate.DECLARED, "uninstall")
                },
                namespace("auth", Capability.AUTH) { declared("status", "confirm") },
                namespace("autostart", Capability.APPOPS) {
                    declared("status")
                    prompted("set_gate")
                },
                namespace("clipboard", Capability.CLIPBOARD_READ) { prompted("read") },
                namespace("device", Capability.DEVICE_INFO) { declared("snapshot") },
                namespace("display", Capability.DISPLAY) {
                    declared("status")
                    prompted(
                        "set_size",
                        "set_density",
                        "set_min_refresh",
                        "set_max_refresh",
                        "reset",
                    )
                },
                namespace("files", Capability.FILES_READ) {
                    declared("status", "storages", "can_install")
                    declared("stop_search")
                    followed("found")
                    followed("found_paths")
                    byArguments(
                        listOf(Capability.FILES_ROOT, Capability.FILES_PROFILES),
                        ApiMethod.Gate.PROMPTED,
                        "list",
                        "names",
                        "search",
                        "stat",
                        "preview",
                        "read_text",
                        "open",
                        "archive_entries",
                        "open_with",
                        "share",
                        "install",
                    )
                },
                namespace("files", Capability.FILES_WRITE) {
                    declared("resolve", "cancel")
                    followed("job")
                    byArguments(
                        listOf(Capability.FILES_ROOT, Capability.FILES_PROFILES),
                        ApiMethod.Gate.PROMPTED,
                        "mkdir",
                        "create_file",
                        "rename",
                        "chmod",
                        "chown",
                        "write_text",
                        "write",
                        "start",
                    )
                },
                namespace("foreground", Capability.FOREGROUND) {
                    declaredByAny(listOf(Capability.FOREGROUND_ANY), "status", "clear")
                    prompted("set")
                },
                namespace("foreground", Capability.FOREGROUND_ANY) { prompted("set_any") },
                namespace("gallery", Capability.GALLERY) { declared("save") },
                namespace("storage", Capability.STORAGE) {
                    declared("write", "open", "list", "share", "delete")
                },
                namespace("files", Capability.FILES_ROOT) {
                    declared("system")
                    prompted("set_system_writable")
                },
                namespace("firewall", Capability.FIREWALL_ROOT) {
                    prompted("set_wifi_blocked")
                },
                namespace("firewall", Capability.FIREWALL) {
                    declared("status", "rules")
                    prompted("set_blocked", "set_mobile_only", "set_chain", "set_gate")
                },
                namespace("force_dark", Capability.FORCEDARK) {
                    declared("status")
                    prompted("set_enabled", "set_forced", "restart")
                },
                namespace("installer", Capability.INSTALLER) {
                    declared("options", "save_options", "users", "take_inbox", "stage", "inspect")
                    declared("cancel", "open_app")
                    followed("job")
                    prompted("start_server", "start")
                },
                namespace("lockdown", Capability.LOCKDOWN) {
                    declared("status")
                    prompted("check", "start")
                },
                namespace("logcat", Capability.LOGCAT) {
                    followed("capture")
                    declared(
                        "dismiss_stop",
                        "apps",
                        "sessions",
                        "read",
                        "share",
                        "delete",
                    )
                    prompted("start", "stop")
                },
                namespace("monet", Capability.MONET) {
                    declared("theme", "styles", "wallpaper_seed")
                    prompted("apply_preset", "apply_wallpaper")
                },
                namespace("network_hold", Capability.NETWORK_HOLD) {
                    declared("status", "ready", "unset")
                    prompted("set")
                },
                namespace("notifications", Capability.NOTIFICATIONS) {
                    declared("status", "show", "cancel")
                },
                namespace("pins", Capability.PINS) {
                    declared("list", "toggle", "clear")
                    instant("list", "toggle", "clear")
                },
                namespace("power", Capability.POWER_ACTIONS) {
                    prompted("reboot", "shutdown", "screen_off", "restart_system_ui")
                },
                namespace("power", Capability.POWER_CONTROL) {
                    declared("charging", "cpu")
                    prompted("set_charge_limit", "set_cpu", "reset_cpu")
                },
                namespace("prefs", Capability.PREFS) {
                    declared("get", "set", "delete", "keys")
                    instant("get", "set", "delete", "keys")
                },
                namespace("profiles", Capability.PROFILES_MANAGE) {
                    declaredByAny(listOf(Capability.PROFILES_CROSSING), "list")
                    declared("open_settings")
                    prompted("create", "set_paused", "add_app", "remove_app", "delete")
                },
                namespace("profiles", Capability.PROFILES_CROSSING) {
                    declared("crossings")
                    prompted("set_crossing", "reach", "set_connected", "set_directory_search")
                },
                namespace("quick_tiles", Capability.QUICKTILES) { declared("list", "set_enabled") },
                namespace("ringer", Capability.RINGER) {
                    declared("status")
                    prompted("set_enabled")
                },
                namespace("rotation", Capability.ROTATION) {
                    declared("status")
                    prompted("set_enabled", "set_mode")
                },
                namespace("screenshot", Capability.SCREENSHOT) {
                    declared("status")
                    byArguments(
                        listOf(Capability.SCREENSHOT_SECURE),
                        ApiMethod.Gate.PROMPTED,
                        "check",
                        "take",
                    )
                },
                namespace("settings", Capability.SETTINGS) {
                    declaredByAny(
                        listOf(Capability.SETTINGS_ANY_READ, Capability.SETTINGS_ANY_WRITE),
                        "names",
                        "status",
                    )
                    declaredByAny(listOf(Capability.SETTINGS_ANY_READ), "unwatch")
                    declaredByAny(listOf(Capability.SETTINGS_ANY_WRITE), "reset", "keep")
                    prompted("get", "set", "watch")
                },
                namespace("settings", Capability.SETTINGS_ANY_READ) {
                    prompted("get_any", "watch_any")
                },
                namespace("settings", Capability.SETTINGS_ANY_WRITE) { prompted("set_any") },
                namespace("shell", Capability.SHELL) {
                    declared("open", "clear", "suggestions", "complete", "library")
                    followed("output")
                    prompted("run", "stop")
                },
                namespace("shortcuts", Capability.SHORTCUTS) {
                    declared("status", "clear")
                    prompted("set")
                },
                namespace("thermal", Capability.POWER_THERMAL) {
                    declared("telemetry")
                    followed("telemetry")
                    prompted("set_mode", "set_profile")
                },
                namespace("trial", Capability.TRIAL) {
                    declared("status", "stop")
                    prompted("start")
                },
                namespace("wifi", Capability.WIFI) {
                    declared("backup_name")
                    prompted(
                        "status",
                        "networks",
                        "connect",
                        "forget",
                        "forget_all",
                        "export_backup",
                        "import_backup",
                    )
                },
            )
            .flatten()
            .associateBy { it.path }

    /** The chunk that turns the prelude's templates into `kiri.<namespace>`. */
    fun luaInstall(): String =
        methods.keys.joinToString(prefix = "kiri._install_api({ ", postfix = " }, ") { "\"$it\"" } +
            methods.values
                .filter { it.isFollowed }
                .joinToString(prefix = "{ ", postfix = " })") { "[\"${it.path}\"] = true" }

    /**
     * Why a screen cannot make this call outside `kiri.spawn`, where it would stand still until the
     * answer.
     */
    fun waitError(path: String): String =
        "kiri.$path waits for its answer, so call it inside kiri.spawn"

    private class NamespaceScope(
        private val namespace: String,
        private val capability: Capability,
    ) {
        val methods = mutableListOf<ApiMethod>()

        fun declared(vararg names: String) = add(names, ApiMethod.Gate.DECLARED)

        fun prompted(vararg names: String) = add(names, ApiMethod.Gate.PROMPTED)

        fun declaredByAny(others: List<Capability>, vararg names: String) {
            names.mapTo(methods) {
                ApiMethod(namespace, it, capability, ApiMethod.Gate.DECLARED, alternatives = others)
            }
        }

        fun byArguments(others: List<Capability>, gate: ApiMethod.Gate, vararg names: String) {
            names.mapTo(methods) {
                ApiMethod(
                    namespace,
                    it,
                    capability,
                    gate,
                    alternatives = others,
                    needs = ApiMethod.Needs.BY_ARGUMENTS,
                )
            }
        }

        /**
         * After one of the others, for a function of theirs, or by itself for one that is declared.
         */
        fun followed(name: String) {
            val known = methods.indexOfFirst { it.name == name }
            val method =
                ApiMethod(namespace, name, capability, ApiMethod.Gate.DECLARED, isFollowed = true)
            if (known < 0) methods += method
            else methods[known] = methods[known].copy(isFollowed = true)
        }

        /** After one of the others, for functions of theirs. */
        fun instant(vararg names: String) {
            for (name in names) {
                val known = methods.indexOfFirst { it.name == name }
                methods[known] = methods[known].copy(isInstant = true)
            }
        }

        private fun add(names: Array<out String>, gate: ApiMethod.Gate) {
            names.mapTo(methods) { ApiMethod(namespace, it, capability, gate) }
        }
    }

    private fun namespace(
        name: String,
        capability: Capability,
        fill: NamespaceScope.() -> Unit,
    ): List<ApiMethod> = NamespaceScope(name, capability).apply(fill).methods
}
