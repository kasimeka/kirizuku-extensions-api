package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.RiskLevel

/** One public Lua function, `kiri.<namespace>.<name>`. */
data class ApiMethod(
    val namespace: String,
    val name: String,
    val capability: Capability,
    val gate: Gate,
) {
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
    }

    val path: String
        get() = "$namespace.$name"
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
                namespace("accessibility", Capability.ACCESSIBILITY) {
                    declared("status", "services")
                    prompted("set_enabled", "set_keep_alive", "set_auto_boot")
                },
                namespace("activities", Capability.ACTIVITIES) {
                    declared("apps", "list", "favorites", "toggle_favorite", "remove_favorite")
                    declared("flags", "parse_uri", "targets")
                    prompted("launch", "start", "broadcast")
                },
                namespace("apks", Capability.MERGESPLITS) {
                    declared("open", "merge", "job", "cancel")
                },
                namespace("app", Capability.APP) {
                    declared("status", "opened")
                    prompted("add", "remove")
                },
                namespace("app_log", Capability.LOGCAT) {
                    declared("entries", "export", "share", "clear")
                    prompted("collect")
                },
                namespace("appops", Capability.APPOPS) {
                    declared("modes", "denied")
                    prompted("set_mode", "set_blocked")
                },
                namespace("apps", Capability.APPS_READ) {
                    declared("installed", "copies", "launchable")
                },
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
                    declared("found", "found_paths", "stop_search")
                    prompted("list", "names", "search", "stat", "preview", "read_text")
                    prompted("archive_entries", "open_with", "install")
                },
                namespace("files", Capability.FILES_WRITE) {
                    declared("job", "resolve", "cancel")
                    prompted(
                        "mkdir",
                        "create_file",
                        "rename",
                        "chmod",
                        "chown",
                        "write_text",
                        "start",
                    )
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
                    declared("job", "cancel", "open_app")
                    prompted("start_server", "start")
                },
                namespace("logcat", Capability.LOGCAT) {
                    declared(
                        "status",
                        "lines",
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
                namespace("notifications", Capability.NOTIFICATIONS) {
                    declared("status", "show", "cancel")
                },
                namespace("pins", Capability.PINS) { declared("list", "toggle", "clear") },
                namespace("power", Capability.POWER_ACTIONS) {
                    prompted("reboot", "shutdown", "screen_off")
                },
                namespace("prefs", Capability.PREFS) { declared("get", "set", "delete", "keys") },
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
                    prompted("check", "take")
                },
                namespace("shell", Capability.SHELL) {
                    declared("open", "poll", "clear", "suggestions", "complete", "library")
                    prompted("run", "stop")
                },
                namespace("shortcuts", Capability.SHORTCUTS) {
                    declared("status", "clear")
                    prompted("set")
                },
                namespace("thermal", Capability.POWER_THERMAL) {
                    declared("telemetry")
                    prompted("set_mode", "set_profile")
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
        methods.keys.joinToString(prefix = "kiri._install_api({ ", postfix = " })") { "\"$it\"" }

    private class NamespaceScope(
        private val namespace: String,
        private val capability: Capability,
    ) {
        val methods = mutableListOf<ApiMethod>()

        fun declared(vararg names: String) = add(names, ApiMethod.Gate.DECLARED)

        fun prompted(vararg names: String) = add(names, ApiMethod.Gate.PROMPTED)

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
