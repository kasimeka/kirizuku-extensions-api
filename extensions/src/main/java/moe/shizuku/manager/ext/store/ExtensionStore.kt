package moe.shizuku.manager.ext.store

import android.content.Context
import android.content.SharedPreferences
import android.content.res.AssetManager
import androidx.core.content.edit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.util.zip.ZipInputStream
import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionChannel
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ListedUse
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.manifest.ManifestText
import moe.shizuku.manager.ext.manifest.RepoName
import moe.shizuku.manager.ext.manifest.ServerEvent
import moe.shizuku.manager.ext.runtime.ExtensionLogEvent
import moe.shizuku.manager.ext.runtime.ExtensionLogger
import org.json.JSONArray
import org.json.JSONObject

sealed interface ExtensionSource {
    data class BuiltIn(val assetPrefix: String) : ExtensionSource

    data class User(val directory: File) : ExtensionSource
}

/** What an extension is updated from. */
sealed interface ExtensionTrack {
    data object Releases : ExtensionTrack

    /**
     * The code on the repository's default branch, as of [commit]. [revision] is of the extension's
     * own files, which most commits to a repository of several leave alone.
     */
    data class Head(val commit: String, val revision: String) : ExtensionTrack {
        internal fun encoded(): String = "$commit $revision"

        internal companion object {
            fun decoded(raw: String): Head? =
                raw.split(' ')
                    .takeIf { it.size == 2 }
                    ?.let { (commit, revision) ->
                        Head(commit, revision)
                    }
        }
    }
}

data class InstalledExtension(
    val manifest: ExtensionManifest,
    val source: ExtensionSource,
    val enabled: Boolean,
    val hidden: Boolean = false,
    val track: ExtensionTrack = ExtensionTrack.Releases,
) {
    val builtIn: Boolean
        get() = source is ExtensionSource.BuiltIn
}

sealed interface InstallResult {
    data class Ok(val manifest: ExtensionManifest) : InstallResult

    data class Err(val reason: String) : InstallResult
}

/**
 * Manages built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`)
 * Lua extensions.
 */
class ExtensionStore(
    filesDir: File,
    private val prefs: SharedPreferences,
    private val assets: AssetManager,
    private val logger: ExtensionLogger = ExtensionLogger.NOOP,
    /** The user's language tags, the closest first. */
    private val languages: () -> List<String> = { emptyList() },
) {
    constructor(
        context: Context,
        logger: ExtensionLogger = ExtensionLogger.NOOP,
        languages: () -> List<String> = { emptyList() },
    ) : this(
        filesDir = context.applicationContext.filesDir,
        prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE),
        assets = context.applicationContext.assets,
        logger = logger,
        languages = languages,
    )

    private val rootDir: File = File(filesDir, EXTENSIONS_DIR)
    private val swapping = Any()

    fun preludeSource(): String =
        assets.open("extensions/_prelude.lua").bufferedReader().use { it.readText() }

    fun listBuiltIn(): List<InstalledExtension> {
        val entries = runCatching { assets.list("extensions") }.getOrNull() ?: return emptyList()
        return entries
            .filter { !it.startsWith("_") }
            .mapNotNull { id ->
                val prefix = "extensions/$id"
                val source =
                    runCatching {
                            assets.open("$prefix/manifest.lua").bufferedReader().use {
                                it.readText()
                            }
                        }
                        .getOrNull() ?: return@mapNotNull null
                val manifest = manifestOf(builtInMetaKey(id), source)
                if (manifest == null) logger.log(ExtensionLogEvent.LOAD_FAILED, id)
                manifest?.let {
                    InstalledExtension(
                        manifest = it.inFirstOf(languages()),
                        source = ExtensionSource.BuiltIn(prefix),
                        enabled = prefs.getBoolean(enabledKey(id), it.startsOn),
                        hidden = prefs.getBoolean(hiddenKey(id), !it.defaultInstalled),
                        track = trackOf(id),
                    )
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    fun listUser(): List<InstalledExtension> {
        putBackCutShort()
        val dirs =
            rootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
                ?: return emptyList()
        return dirs
            .mapNotNull { dir ->
                val source =
                    runCatching { File(dir, "manifest.lua").readText() }.getOrNull()
                        ?: return@mapNotNull null
                manifestOf(userMetaKey(dir.name), source)?.let {
                    val id = it.id.value
                    InstalledExtension(
                        manifest = it.inFirstOf(languages()),
                        source = ExtensionSource.User(dir),
                        enabled = isEnabled(it.id),
                        hidden = prefs.getBoolean(hiddenKey(id), false),
                        track = trackOf(id),
                    )
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    /** Runs the Lua of a manifest once for as long as [source] stays the same. */
    private fun manifestOf(cacheKey: String, source: String): ExtensionManifest? =
        cachedManifest(prefs.getString(cacheKey, null), source)
            ?: (ManifestLoader.load(source) as? ManifestResult.Ok)?.manifest?.also {
                cacheManifest(cacheKey, it, source)
            }

    /**
     * Merges built-in APK assets and user-installed extensions by [ExtensionId] so the newest
     * version always wins (whether bundled in the APK or downloaded from GitHub).
     */
    fun listEffective(): List<InstalledExtension> = newestOf(listBuiltIn(), listUser())

    private fun trackOf(id: String): ExtensionTrack =
        prefs.getString(headKey(id), null)?.let(ExtensionTrack.Head::decoded)
            ?: ExtensionTrack.Releases

    fun isEnabled(id: ExtensionId): Boolean {
        val key = enabledKey(id.value)
        return if (prefs.contains(key)) prefs.getBoolean(key, true) else id !in startingOff
    }

    /** Those that come with the app and stay off until the user turns them on. */
    private val startingOff: Set<ExtensionId> by lazy {
        listBuiltIn().map { it.manifest }.filterNot { it.startsOn }.mapTo(mutableSetOf()) { it.id }
    }

    fun readEntrySource(extension: InstalledExtension): String {
        val entry = extension.manifest.entry
        return when (val source = extension.source) {
            is ExtensionSource.BuiltIn ->
                assets.open("${source.assetPrefix}/$entry").bufferedReader().use { it.readText() }
            is ExtensionSource.User -> File(source.directory, entry).readText()
        }
    }

    fun readModuleSource(extension: InstalledExtension, moduleName: String): String? {
        val normalized = moduleName.replace('.', '/') + ".lua"
        if (!ManifestLoader.isSafeRelativePath(normalized)) return null
        return when (val source = extension.source) {
            is ExtensionSource.BuiltIn ->
                runCatching {
                        assets.open("${source.assetPrefix}/$normalized").bufferedReader().use {
                            it.readText()
                        }
                    }
                    .getOrNull()
            is ExtensionSource.User -> {
                val dir = source.directory
                val target = File(dir, normalized)
                val canonicalRoot = dir.canonicalPath + File.separator
                if (!target.canonicalPath.startsWith(canonicalRoot) || !target.isFile) null
                else target.readText()
            }
        }
    }

    /**
     * Parses and validates a package archive or single `.lua` file before asking the user for
     * capability approval.
     */
    fun inspectPackage(bytes: ByteArray, fileName: String): ManifestResult =
        when (val read = readManifest(bytes, fileName)) {
            is ManifestResult.Ok -> ManifestResult.Ok(read.manifest.inFirstOf(languages()))
            is ManifestResult.Err -> read
        }

    private fun readManifest(bytes: ByteArray, fileName: String): ManifestResult {
        if (bytes.size > ARCHIVE_BYTES_MAX) {
            return ManifestResult.Err("package exceeds $ARCHIVE_MIB_MAX MB limit")
        }
        if (fileName.endsWith(".lua", ignoreCase = true)) {
            return ManifestLoader.load(bytes.toString(Charsets.UTF_8))
        }
        val files = extractToMemory(bytes) ?: return ManifestResult.Err("invalid extension archive")
        val manifestSrc =
            files["manifest.lua"]?.toString(Charsets.UTF_8)
                ?: return ManifestResult.Err("archive is missing manifest.lua")
        return ManifestLoader.load(manifestSrc)
    }

    fun installPackage(
        bytes: ByteArray,
        fileName: String,
        track: ExtensionTrack = ExtensionTrack.Releases,
    ): InstallResult {
        if (bytes.size > ARCHIVE_BYTES_MAX) {
            return InstallResult.Err("package exceeds $ARCHIVE_MIB_MAX MB limit")
        }
        val files =
            if (fileName.endsWith(".lua", ignoreCase = true)) {
                mapOf("manifest.lua" to bytes, ExtensionManifest.DEFAULT_ENTRY to bytes)
            } else {
                extractToMemory(bytes)
                    ?: return InstallResult.Err("invalid or unsafe extension archive")
            }
        val manifestSrc =
            files["manifest.lua"]?.toString(Charsets.UTF_8)
                ?: return InstallResult.Err("missing manifest.lua")
        val manifest =
            when (val parsed = ManifestLoader.load(manifestSrc)) {
                is ManifestResult.Ok -> parsed.manifest
                is ManifestResult.Err -> return InstallResult.Err(parsed.reason)
            }
        if (!files.containsKey(manifest.entry)) {
            return InstallResult.Err("missing entry file: ${manifest.entry}")
        }
        if (!rootDir.exists() && !rootDir.mkdirs()) {
            return InstallResult.Err("cannot create extensions directory")
        }
        val wasInstalled = File(rootDir, manifest.id.value).exists() && !isHidden(manifest.id)
        val staging = File(rootDir, ".installing-${manifest.id.value}")
        staging.deleteRecursively()
        if (!staging.mkdirs()) return InstallResult.Err("cannot create staging directory")
        return runCatching {
                files.forEach { (relPath, data) ->
                    val out = File(staging, relPath)
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                }
                if (!swapIn(staging, manifest.id.value)) {
                    staging.deleteRecursively()
                    return@runCatching InstallResult.Err("cannot finalize extension directory")
                }
                // An update leaves one that is off as it is, and is no choice of the user's.
                val isUpdate = listBuiltIn().any { it.manifest.id == manifest.id && !it.hidden } || wasInstalled
                prefs.edit {
                    if (!isUpdate) putBoolean(enabledKey(manifest.id.value), true)
                    putBoolean(hiddenKey(manifest.id.value), false)
                    when (track) {
                        ExtensionTrack.Releases -> remove(headKey(manifest.id.value))
                        is ExtensionTrack.Head ->
                            putString(headKey(manifest.id.value), track.encoded())
                    }
                }
                cacheManifest(userMetaKey(manifest.id.value), manifest, manifestSrc)
                logger.log(ExtensionLogEvent.INSTALLED, manifest.id.value)
                InstallResult.Ok(manifest.inFirstOf(languages()))
            }
            .getOrElse { e ->
                staging.deleteRecursively()
                InstallResult.Err(e.message ?: "install failed")
            }
    }

    /** Moves [staging] to the place of [id], or leaves there what was there. */
    private fun swapIn(staging: File, id: String): Boolean =
        synchronized(swapping) {
            val dest = File(rootDir, id)
            val old = File(rootDir, OLD_PREFIX + id)
            val isFree =
                (!old.exists() || old.deleteRecursively()) && (!dest.exists() || dest.renameTo(old))
            val isIn = isFree && staging.renameTo(dest)
            if (isIn) old.deleteRecursively() else if (isFree) old.renameTo(dest)
            isIn
        }

    /** After a process that died while it was replacing a version. */
    private fun putBackCutShort() {
        synchronized(swapping) {
            rootDir
                .listFiles { file -> file.name.startsWith(OLD_PREFIX) }
                .orEmpty()
                .forEach { old ->
                    val dest = File(rootDir, old.name.removePrefix(OLD_PREFIX))
                    if (dest.exists()) old.deleteRecursively() else old.renameTo(dest)
                }
        }
    }

    fun setEnabled(id: ExtensionId, enabled: Boolean) {
        prefs.edit { putBoolean(enabledKey(id.value), enabled) }
    }

    fun isHidden(id: ExtensionId): Boolean = prefs.getBoolean(hiddenKey(id.value), false)

    fun setHidden(id: ExtensionId, hidden: Boolean) {
        prefs.edit { putBoolean(hiddenKey(id.value), hidden) }
    }

    private fun cacheManifest(key: String, manifest: ExtensionManifest, src: String) {
        prefs.edit { putString(key, encodeManifest(manifest, src)) }
    }

    /** Whether the user, or the app for them, ever turned it on or off. */
    fun hasChoice(id: ExtensionId): Boolean = prefs.contains(enabledKey(id.value))

    /**
     * Moves what the user chose for the extensions [old] to [new], which has taken their place. It
     * is on when any of them was, unless the user has chosen for it already. True when there was
     * something to move.
     */
    fun replace(old: List<ExtensionId>, new: ExtensionId): Boolean {
        val left = old.filter(::hasLeftovers)
        if (left.isEmpty()) return false
        if (!hasChoice(new)) {
            val isOn = old.any { isEnabled(it) && !isHidden(it) }
            prefs.edit {
                putBoolean(enabledKey(new.value), isOn)
                putBoolean(hiddenKey(new.value), old.all(::isHidden))
            }
        }
        left.forEach {
            val _ = uninstall(it)
        }
        return true
    }

    private fun hasLeftovers(id: ExtensionId): Boolean =
        listOf(enabledKey(id.value), hiddenKey(id.value), headKey(id.value)).any(prefs::contains) ||
            File(rootDir, id.value).exists()

    fun uninstall(id: ExtensionId): Boolean {
        val removed =
            synchronized(swapping) {
                // The old one first, which would otherwise be put back in the place of the other.
                listOf(OLD_PREFIX + id.value, id.value)
                    .map { File(rootDir, it) }
                    .all { !it.exists() || it.deleteRecursively() }
            }
        if (removed) {
            prefs.edit {
                remove(enabledKey(id.value))
                remove(hiddenKey(id.value))
                remove(userMetaKey(id.value))
                remove(headKey(id.value))
            }
            logger.log(ExtensionLogEvent.REMOVED, id.value)
        }
        return removed
    }

    private fun extractToMemory(zipBytes: ByteArray): Map<String, ByteArray>? {
        val files = LinkedHashMap<String, ByteArray>()
        var total = 0L
        var entries = 0
        val ok = runCatching {
            ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
                while (true) {
                    val entry = zis.nextEntry ?: break
                    entries++
                    if (entries > ENTRIES_MAX) return null
                    if (entry.isDirectory) continue
                    val name = entry.name.removePrefix("./")
                    if (!ManifestLoader.isSafeRelativePath(name)) return null
                    val remaining =
                        minOf(FILE_BYTES_MAX.toLong(), UNPACKED_BYTES_MAX - total).toInt()
                    val data = readBounded(zis, remaining) ?: return null
                    total += data.size
                    files[name] = data
                }
            }
        }
        return if (ok.isSuccess) files else null
    }

    private fun enabledKey(id: String): String = "enabled_$id"

    private fun hiddenKey(id: String): String = "hidden_$id"

    private fun builtInMetaKey(id: String): String = "meta_builtin_$id"

    private fun userMetaKey(id: String): String = "meta_user_$id"

    private fun headKey(id: String): String = "head_$id"

    companion object {
        const val OFFICIAL_REPO = "kasimeka/kirizuku-extensions"

        /** Listed even when GitHub's search does not answer. */
        val OFFICIAL_REPOS: List<String> =
            listOf(
                OFFICIAL_REPO,
                "kasimeka/kiri-app-manager",
                "kasimeka/kiri-files",
                "kasimeka/kiri-screenshot",
            )

        private const val PREFS_NAME = "lua_extensions"
        private const val EXTENSIONS_DIR = "extensions"
        private const val OLD_PREFIX = ".old-"
        private const val ARCHIVE_MIB_MAX = 8
        const val ARCHIVE_BYTES_MAX = ARCHIVE_MIB_MAX * 1024 * 1024
        private const val UNPACKED_BYTES_MAX = 16 * 1024 * 1024
        private const val FILE_BYTES_MAX = 1024 * 1024
        private const val ENTRIES_MAX = 256
        private const val STREAM_BUFFER_BYTES = 8 * 1024

        /**
         * One per extension: the newest version, and of two alike the built-in one, unless the user
         * follows the code between two versions.
         */
        internal fun newestOf(
            builtIn: List<InstalledExtension>,
            user: List<InstalledExtension>,
        ): List<InstalledExtension> {
            val merged = builtIn.associateByTo(LinkedHashMap()) { it.manifest.id.value }
            user.forEach { ext ->
                val existing = merged[ext.manifest.id.value]
                val wins =
                    when {
                        existing == null -> true
                        ext.track is ExtensionTrack.Head ->
                            !isNewerVersion(existing.manifest.version, ext.manifest.version)
                        else -> isNewerVersion(ext.manifest.version, existing.manifest.version)
                    }
                if (wins) {
                    merged[ext.manifest.id.value] = ext
                }
            }
            return merged.values.sortedBy { it.manifest.name.lowercase() }
        }

        internal fun encodeManifest(manifest: ExtensionManifest, src: String): String {
            val obj =
                JSONObject()
                    .put("src", src)
                    .put("id", manifest.id.value)
                    .put("name", manifest.name)
                    .put("version", manifest.version)
                    .put("description", manifest.description)
                    .put("icon", manifest.icon)
                    .put("api", ExtensionManifest.CURRENT_API_VERSION)
                    .put("minSdk", manifest.minSdk)
                    .put("entry", manifest.entry)
                    .put("repo", manifest.repo?.value)
                    .put("hasUi", manifest.hasUi)
                    .put("defaultInstalled", manifest.defaultInstalled)
                    .put("capabilities", JSONArray(manifest.capabilities.map { it.id }))
                    .put(
                        "hooks",
                        JSONObject()
                            .put("isSupported", manifest.hooks.isSupported)
                            .put("isActive", manifest.hooks.isActive)
                            .put("switch", manifest.hooks.switch)
                            .put(
                                "onServerChanged",
                                JSONArray(manifest.hooks.onServerChanged.map { it.wire }),
                            )
                            .put("onShortcut", manifest.hooks.onShortcut)
                            .put("onAppChanged", manifest.hooks.onAppChanged)
                            .put("onSettingChanged", manifest.hooks.onSettingChanged)
                            .put("onFirstAccess", manifest.hooks.onFirstAccess)
                            .put("onNotificationAction", manifest.hooks.onNotificationAction),
                    )
                    .put("app", manifest.app?.toJson())
                    .put("watchedApps", JSONArray(manifest.watchedApps.map { it.value }))
                    .put(
                        "settings",
                        manifest.settings.toJson(),
                    )
                    .put("accessibilityServices", manifest.accessibilityServices.toJson())
                    .put("introduction", JSONArray(manifest.introduction))
                    .put("channels", JSONArray(manifest.channels.map { it.toJson() }))
                    .put(
                        "translations",
                        JSONObject().also { all ->
                            manifest.translations.forEach { (tag, text) ->
                                all.put(tag, text.toJson())
                            }
                        },
                    )
            return obj.toString()
        }

        /**
         * Null once the manifest is no longer [src], as after an update of the app that brings
         * another version.
         */
        internal fun cachedManifest(raw: String?, src: String): ExtensionManifest? {
            if (raw == null) return null
            return runCatching {
                    val obj = JSONObject(raw)
                    if (obj.optString("src") != src) return null
                    if (obj.getInt("api") != ExtensionManifest.CURRENT_API_VERSION) return null
                    val extId = ExtensionId.parse(obj.getString("id")) ?: return null
                    val capsArr = obj.optJSONArray("capabilities") ?: JSONArray()
                    val caps = buildSet {
                        for (i in 0 until capsArr.length()) {
                            Capability.fromId(capsArr.getString(i))?.let(::add)
                        }
                    }
                    val hooksObj = obj.optJSONObject("hooks") ?: JSONObject()
                    ExtensionManifest(
                        id = extId,
                        name = obj.getString("name"),
                        version = obj.getString("version"),
                        description = obj.optString("description", ""),
                        icon =
                            obj.optString("icon", ExtensionManifest.DEFAULT_ICON).ifBlank {
                                ExtensionManifest.DEFAULT_ICON
                            },
                        minSdk = obj.optInt("minSdk", 1),
                        entry = obj.optString("entry", ExtensionManifest.DEFAULT_ENTRY),
                        capabilities = caps,
                        hooks =
                            ExtensionHooks(
                                isSupported = hooksObj.optBoolean("isSupported", false),
                                isActive = hooksObj.optBoolean("isActive", false),
                                switch = hooksObj.optBoolean("switch", false),
                                onServerChanged =
                                    hooksObj
                                        .getJSONArray("onServerChanged")
                                        .strings()
                                        .mapNotNull(ServerEvent::of)
                                        .toSet(),
                                onShortcut = hooksObj.optBoolean("onShortcut", false),
                                onAppChanged = hooksObj.optBoolean("onAppChanged", false),
                                onSettingChanged = hooksObj.getBoolean("onSettingChanged"),
                                onFirstAccess = hooksObj.getBoolean("onFirstAccess"),
                                onNotificationAction = hooksObj.getBoolean("onNotificationAction"),
                            ),
                        repo =
                            if (obj.isNull("repo")) null else RepoName.parse(obj.getString("repo")),
                        hasUi = obj.optBoolean("hasUi", true),
                        defaultInstalled = obj.optBoolean("defaultInstalled", true),
                        app = obj.optJSONObject("app")?.let(ExtensionApp::fromJson),
                        watchedApps =
                            obj.getJSONArray("watchedApps")
                                .strings()
                                .mapNotNull(PackageName::parse)
                                .toSet(),
                        settings = obj.getJSONObject("settings").listed(AndroidSetting::parse),
                        accessibilityServices =
                            obj.getJSONObject("accessibilityServices")
                                .listed(AccessibilityServiceId::parse),
                        introduction = obj.getJSONArray("introduction").strings(),
                        channels = ExtensionChannel.allFromJson(obj.getJSONArray("channels")),
                        translations = ManifestText.allFromJson(obj.optJSONObject("translations")),
                    )
                }
                .getOrNull()
        }

        private fun JSONArray.strings(): List<String> = (0..<length()).map(::getString)

        private fun Map<*, ListedUse>.toJson(): JSONObject =
            JSONObject().also { all ->
                forEach { (thing, use) -> all.put(thing.toString(), use.wire) }
            }

        private fun <T : Comparable<T>> JSONObject.listed(read: (String) -> T?): Map<T, ListedUse> =
            keys()
                .asSequence()
                .map { key ->
                    checkNotNull(read(key)) to checkNotNull(ListedUse.of(getString(key)))
                }
                .toMap()
                .toSortedMap()

        /**
         * Returns `true` when [candidate] is strictly newer than [current] by numeric dot-separated
         * components.
         */
        fun isNewerVersion(candidate: String, current: String): Boolean {
            val candParts = parseVersionParts(candidate)
            val currParts = parseVersionParts(current)
            if (candParts.isEmpty()) return false
            val len = maxOf(candParts.size, currParts.size)
            for (i in 0 until len) {
                val a = candParts.getOrElse(i) { 0 }
                val b = currParts.getOrElse(i) { 0 }
                if (a != b) return a > b
            }
            return false
        }

        private fun parseVersionParts(raw: String): List<Int> {
            val cleaned =
                raw.trim()
                    .removePrefix("v")
                    .removePrefix("V")
                    .substringBefore('-')
                    .substringBefore('+')
            if (cleaned.isEmpty()) return emptyList()
            return cleaned.split('.').mapNotNull { it.toIntOrNull() }
        }

        /**
         * Reads up to [maxBytes] from [input], returning `null` immediately if the stream exceeds
         * the cap.
         */
        fun readBounded(input: InputStream, maxBytes: Int): ByteArray? {
            if (maxBytes < 0) return null
            val out = ByteArrayOutputStream(minOf(maxBytes, STREAM_BUFFER_BYTES))
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}
