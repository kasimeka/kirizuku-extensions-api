package moe.shizuku.manager.ext.cap

import java.util.concurrent.ConcurrentHashMap

enum class RiskLevel {
    STANDARD,
    ELEVATED,
    HIGH,
}

/**
 * Capability slice an extension may declare in `manifest.lua`.
 *
 * All built-in kirizuku capabilities are pre-registered in the companion object. Other Shizuku
 * managers embedding `:extensions` can register custom capabilities via [register].
 */
data class Capability(
    val id: String,
    val risk: RiskLevel,
    val label: String,
    val summary: String,
) {
    init {
        require(id.isNotBlank()) { "capability id must not be blank" }
    }

    companion object {
        private val registry = ConcurrentHashMap<String, Capability>()

        fun register(capability: Capability): Capability {
            registry[capability.id] = capability
            return capability
        }

        fun fromId(id: String): Capability? = registry[id]

        val APPS_READ =
            register(
                Capability(
                    "apps.read",
                    RiskLevel.STANDARD,
                    "Read installed apps",
                    "List apps, labels, and users",
                )
            )
        val APPS_MANAGE =
            register(
                Capability(
                    "apps.manage",
                    RiskLevel.HIGH,
                    "Manage apps",
                    "Freeze, limit, uninstall and restore any app but kirizuku",
                )
            )
        val APPS_MANAGE_KIRIZUKU =
            register(
                Capability(
                    "apps.manage_kirizuku",
                    RiskLevel.HIGH,
                    "Manage kirizuku",
                    "Freeze, limit and uninstall kirizuku itself, which can stop it from working",
                )
            )
        val STORAGE =
            register(
                Capability(
                    "storage",
                    RiskLevel.STANDARD,
                    "Own files",
                    "Keep files that no other app can see",
                )
            )
        val GALLERY =
            register(
                Capability(
                    "gallery",
                    RiskLevel.STANDARD,
                    "Save pictures",
                    "Add pictures to your gallery",
                )
            )
        val CLIPBOARD_READ =
            register(
                Capability(
                    "clipboard.read",
                    RiskLevel.ELEVATED,
                    "Read the clipboard",
                    "See what you copied last",
                )
            )
        val APPOPS =
            register(
                Capability(
                    "appops",
                    RiskLevel.ELEVATED,
                    "App Ops",
                    "Read and change per-app operation modes",
                )
            )
        val FIREWALL =
            register(
                Capability(
                    "firewall",
                    RiskLevel.ELEVATED,
                    "Firewall",
                    "Block or allow app network access",
                )
            )
        val FIREWALL_ROOT =
            register(
                Capability(
                    "firewall.root",
                    RiskLevel.HIGH,
                    "Firewall as root",
                    "Block apps on Wi-Fi alone",
                )
            )
        val NETWORK_HOLD =
            register(
                Capability(
                    "network.hold",
                    RiskLevel.HIGH,
                    "Stay offline after a restart",
                    "Keep the phone offline after a restart until the extension is ready",
                )
            )
        val DISPLAY =
            register(
                Capability(
                    "display",
                    RiskLevel.ELEVATED,
                    "Display overrides",
                    "Change resolution, density, and refresh rate",
                )
            )
        val ROTATION =
            register(
                Capability(
                    "rotation",
                    RiskLevel.ELEVATED,
                    "Per-app rotation",
                    "Control orientation overrides",
                )
            )
        val FORCEDARK =
            register(
                Capability(
                    "forcedark",
                    RiskLevel.ELEVATED,
                    "Force dark",
                    "Toggle per-app HWUI force dark",
                )
            )
        val RINGER =
            register(
                Capability(
                    "ringer",
                    RiskLevel.ELEVATED,
                    "Ringer control",
                    "Read and set ringer mode",
                )
            )
        val POWER_ACTIONS =
            register(
                Capability(
                    "power.actions",
                    RiskLevel.HIGH,
                    "Power actions",
                    "Reboot, shut down, turn off the screen, or restart System UI",
                )
            )
        val POWER_THERMAL =
            register(
                Capability(
                    "power.thermal",
                    RiskLevel.ELEVATED,
                    "Power & thermal",
                    "Read thermal telemetry and set power mode",
                )
            )
        val POWER_CONTROL =
            register(
                Capability(
                    "power.control",
                    RiskLevel.HIGH,
                    "Charging and CPU",
                    "Stop charging at a limit and lower the speed of the processor",
                )
            )
        val DEVICE_INFO =
            register(
                Capability(
                    "device.info",
                    RiskLevel.STANDARD,
                    "Device info",
                    "Read battery, CPU, thermal, and memory stats",
                )
            )
        val MONET =
            register(
                Capability(
                    "monet",
                    RiskLevel.ELEVATED,
                    "Color & theme",
                    "Read wallpaper seed and apply Monet overlay settings",
                )
            )
        val ACCESSIBILITY =
            register(
                Capability(
                    "accessibility",
                    RiskLevel.HIGH,
                    "Listed accessibility services",
                    "See or switch the accessibility services its manifest lists, and turn them back on when you turn them off",
                )
            )
        val ACCESSIBILITY_ANY_READ =
            register(
                Capability(
                    "accessibility.any_read",
                    RiskLevel.HIGH,
                    "See any accessibility service",
                    "See which accessibility services are on",
                )
            )
        val ACCESSIBILITY_ANY_WRITE =
            register(
                Capability(
                    "accessibility.any_write",
                    RiskLevel.HIGH,
                    "Switch any accessibility service",
                    "Turn any accessibility service on or off, and back on when you turn it off",
                )
            )
        val ACTIVITIES =
            register(
                Capability(
                    "activities",
                    RiskLevel.ELEVATED,
                    "Activities & intents",
                    "Inspect, launch activities, and send intents",
                )
            )
        val FILES =
            register(
                Capability(
                    "files",
                    RiskLevel.HIGH,
                    "Privileged files",
                    "Read, write, and manage files through Shizuku",
                )
            )
        val FILES_READ =
            register(
                Capability(
                    "files.read",
                    RiskLevel.HIGH,
                    "Read files",
                    "Browse directories, inspect metadata, and read files",
                )
            )
        val FILES_WRITE =
            register(
                Capability(
                    "files.write",
                    RiskLevel.HIGH,
                    "Write files",
                    "Create, rename, edit, move, copy, archive, and delete files",
                )
            )
        val FILES_ROOT =
            register(
                Capability(
                    "files.root",
                    RiskLevel.HIGH,
                    "System files and app data",
                    "Open and change system files and every app's private files, which is as much as root itself",
                )
            )
        val FILES_PROFILES =
            register(
                Capability(
                    "files.profiles",
                    RiskLevel.HIGH,
                    "Files of the work profile",
                    "Open and change the files of the work profile and of other users of the phone",
                )
            )
        val PROFILES_MANAGE =
            register(
                Capability(
                    "profiles.manage",
                    RiskLevel.HIGH,
                    "Manage work profiles",
                    "Create, pause and delete work profiles, and add or remove the apps in them",
                )
            )
        val PROFILES_CROSSING =
            register(
                Capability(
                    "profiles.crossing",
                    RiskLevel.HIGH,
                    "Share with the work profile",
                    "Let files, photos and links cross, connect apps, search the work directory, and see shared accounts",
                )
            )
        val INSTALLER =
            register(
                Capability(
                    "installer",
                    RiskLevel.HIGH,
                    "Package installer",
                    "Inspect and install APK/split bundles",
                )
            )
        val MERGESPLITS =
            register(
                Capability(
                    "mergesplits",
                    RiskLevel.STANDARD,
                    "Merge split APKs",
                    "Merge and sign split APK bundles locally",
                )
            )
        val WIFI =
            register(
                Capability(
                    "wifi",
                    RiskLevel.HIGH,
                    "Wi-Fi credentials",
                    "Read saved Wi-Fi networks, connect, export, or forget",
                )
            )
        val LOGCAT =
            register(
                Capability(
                    "logcat",
                    RiskLevel.ELEVATED,
                    "Logcat & logs",
                    "Capture device logcat and read app logs",
                )
            )
        val QUICKTILES =
            register(
                Capability(
                    "quicktiles",
                    RiskLevel.STANDARD,
                    "Quick Settings tiles",
                    "Enable or disable kirizuku Quick Settings tiles",
                )
            )
        val SHELL =
            register(
                Capability(
                    "shell",
                    RiskLevel.HIGH,
                    "Raw shell",
                    "Run any command through Shizuku",
                )
            )
        val PREFS =
            register(
                Capability(
                    "prefs",
                    RiskLevel.STANDARD,
                    "Extension preferences",
                    "Store private settings for this extension",
                )
            )
        val PINS =
            register(
                Capability(
                    "pins",
                    RiskLevel.STANDARD,
                    "Pinned apps",
                    "Read and update shared pinned apps",
                )
            )
        val APP =
            register(
                Capability(
                    "app",
                    RiskLevel.ELEVATED,
                    "App icon and “Open with”",
                    "Add this extension to your apps and to “Open with”",
                )
            )
        val SCREENSHOT =
            register(
                Capability(
                    "screenshot",
                    RiskLevel.ELEVATED,
                    "Screenshots",
                    "Take pictures of the screen and save them",
                )
            )
        val SCREENSHOT_SECURE =
            register(
                Capability(
                    "screenshot.secure",
                    RiskLevel.HIGH,
                    "Protected windows",
                    "Show in screenshots what apps keep out of them, such as a banking app",
                )
            )
        val FOREGROUND =
            register(
                Capability(
                    "foreground",
                    RiskLevel.HIGH,
                    "Watch listed apps",
                    "See when you open or leave the apps its manifest lists",
                )
            )
        val FOREGROUND_ANY =
            register(
                Capability(
                    "foreground.any",
                    RiskLevel.HIGH,
                    "Watch any app",
                    "See every app you open, and when",
                )
            )
        val SERVER_EVENTS =
            register(
                Capability(
                    "server.events",
                    RiskLevel.STANDARD,
                    "Server events",
                    "Run when Shizuku starts, stops or crashes",
                )
            )
        val SETTINGS =
            register(
                Capability(
                    "settings",
                    RiskLevel.HIGH,
                    "Listed Android settings",
                    "Read or change the Android settings its manifest lists",
                )
            )
        val SETTINGS_ANY_READ =
            register(
                Capability(
                    "settings.any_read",
                    RiskLevel.HIGH,
                    "Read any Android setting",
                    "See the value of every Android setting",
                )
            )
        val SETTINGS_ANY_WRITE =
            register(
                Capability(
                    "settings.any_write",
                    RiskLevel.HIGH,
                    "Change any Android setting",
                    "Change every Android setting but those that protect your phone",
                )
            )
        val SHORTCUTS =
            register(
                Capability(
                    "shortcuts",
                    RiskLevel.ELEVATED,
                    "Button shortcuts",
                    "Run when you press two buttons together",
                )
            )
        val NOTIFICATIONS =
            register(
                Capability(
                    "notifications",
                    RiskLevel.STANDARD,
                    "Notifications",
                    "Show notifications under the extension's name",
                )
            )
        val LOCKDOWN =
            register(
                Capability(
                    "lockdown",
                    RiskLevel.HIGH,
                    "Lock the phone down",
                    "Lock apps until you confirm it's you. It cannot unlock them itself",
                )
            )
        val ACCESS_LOG =
            register(
                Capability(
                    "access.log",
                    RiskLevel.HIGH,
                    "Watch what apps do",
                    "Keep a log of the apps you open, and of when each app uses the camera, microphone, location, contacts, calendar or clipboard",
                )
            )
        val TRIAL =
            register(
                Capability(
                    "trial",
                    RiskLevel.HIGH,
                    "Test an app with its permissions blocked",
                    "Block what an app may use for a while, and see what it tries. Afterwards everything is as it was",
                )
            )
        val AUTH =
            register(
                Capability(
                    "auth",
                    RiskLevel.STANDARD,
                    "Confirm it's you",
                    "Ask for your fingerprint or screen lock before it does something, and learn only whether you confirmed",
                )
            )
        val SWITCH =
            register(
                Capability(
                    "switch",
                    RiskLevel.STANDARD,
                    "Tile & widget switch",
                    "Expose a switch to Quick Settings tiles and widgets",
                )
            )
    }
}
