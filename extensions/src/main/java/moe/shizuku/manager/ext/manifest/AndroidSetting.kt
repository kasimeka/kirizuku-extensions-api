package moe.shizuku.manager.ext.manifest

enum class SettingsTable(val wire: String) {
    SYSTEM("system"),
    SECURE("secure"),
    GLOBAL("global"),
}

/** One of Android's own settings, written as `system/screen_off_timeout`. */
@ConsistentCopyVisibility
data class AndroidSetting private constructor(val table: SettingsTable, val name: String) :
    Comparable<AndroidSetting> {
    /** Whether no extension may change it, whatever the user allowed. */
    val isProtected: Boolean
        get() = name in PROTECTED || PROTECTED_PREFIXES.any(name::startsWith)

    override fun toString(): String = "${table.wire}/$name"

    override fun compareTo(other: AndroidSetting): Int = toString().compareTo(other.toString())

    companion object {
        private const val NAME_LENGTH_MAX = 200
        private val NAME = Regex("[^\\s\\p{Cntrl}]{1,$NAME_LENGTH_MAX}")

        fun of(table: SettingsTable, name: String): AndroidSetting? =
            if (NAME.matches(name)) AndroidSetting(table, name) else null

        fun parse(raw: String): AndroidSetting? =
            SettingsTable.entries
                .firstOrNull { it.wire == raw.substringBefore('/') }
                ?.let { of(it, raw.substringAfter('/', missingDelimiterValue = "")) }

        /**
         * What gives a computer or another app a power that the user otherwise gives by hand. By
         * name alone, since Android has moved several of them from one table to another.
         */
        private val PROTECTED =
            setOf(
                // Debugging, and what keeps a computer out.
                "adb_enabled",
                "adb_wifi_enabled",
                "adb_allowed_connection_time",
                "development_settings_enabled",
                "debug_app",
                "wait_for_debugger",
                "device_provisioned",
                "user_setup_complete",
                // Installing apps, and the check of what is installed.
                "install_non_market_apps",
                "package_verifier_enable",
                "package_verifier_user_consent",
                "verifier_verify_adb_installs",
                // Code that other apps then load.
                "enable_gpu_debug_layers",
                "gpu_debug_app",
                "gpu_debug_layer_app",
                "gpu_debug_layers",
                "gpu_debug_layers_gles",
                // Accessibility services, and the ways to start one.
                "accessibility_enabled",
                "enabled_accessibility_services",
                "touch_exploration_granted_accessibility_services",
                "accessibility_button_target_component",
                "accessibility_button_targets",
                "accessibility_gesture_targets",
                "accessibility_qs_targets",
                "accessibility_shortcut_target_service",
                // Who reads and handles notifications.
                "enabled_notification_listeners",
                "enabled_notification_assistant",
                "enabled_notification_policy_access_packages",
                // Keyboards, assistants and what fills in passwords.
                "default_input_method",
                "enabled_input_methods",
                "assistant",
                "voice_interaction_service",
                "voice_recognition_service",
                "autofill_service",
                "credential_service",
                "credential_service_primary",
                // Other apps that Android trusts with something.
                "always_on_vpn_app",
                "always_on_vpn_lockdown",
                "always_on_vpn_lockdown_whitelist",
                "backup_transport",
                "dialer_default_application",
                "enabled_print_services",
                "enabled_vr_listeners",
                "mock_location",
                "nfc_payment_default_component",
                "sms_default_application",
            )

        /** Which hidden parts of Android apps may use. */
        private val PROTECTED_PREFIXES = listOf("hidden_api_")
    }
}
