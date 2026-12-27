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
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.ExtensionApp
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.manifest.ManifestText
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
    val sourceRepo: String? = null,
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

    fun preludeSource(): String =
        assets.open("extensions/_prelude.lua").bufferedReader().use { it.readText() }

    fun listBuiltIn(): List<InstalledExtension> {
        val entries = runCatching { assets.list("extensions") }.getOrNull() ?: return emptyList()
        return entries
            .filter { !it.startsWith("_") }
            .mapNotNull { id ->
                val enabledPref = prefs.contains(enabledKey(id))
                val hiddenPref = prefs.contains(hiddenKey(id))
                val enabled = prefs.getBoolean(enabledKey(id), true)
                val hidden = prefs.getBoolean(hiddenKey(id), false)
                val repo = currentRepo(id, prefs.getString(repoKey(id), null) ?: OFFICIAL_REPO)
                val prefix = "extensions/$id"
                val manifestSrc =
                    runCatching {
                            assets.open("$prefix/manifest.lua").bufferedReader().use {
                                it.readText()
                            }
                        }
                        .getOrNull() ?: return@mapNotNull null
                val cacheKey = builtInMetaKey(id)
                // Disabled modules serve metadata from cache without touching Lua or creating a VM.
                if (enabledPref && !enabled) {
                    cachedManifest(prefs.getString(cacheKey, null), manifestSrc)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached.inFirstOf(languages()),
                            source = ExtensionSource.BuiltIn(prefix),
                            enabled = false,
                            hidden = if (hiddenPref) hidden else !cached.defaultInstalled,
                            sourceRepo = repo,
                            track = trackOf(id),
                        )
                    }
                }
                when (val parsed = ManifestLoader.load(manifestSrc)) {
                    is ManifestResult.Ok -> {
                        cacheManifest(cacheKey, parsed.manifest, manifestSrc)
                        val resolvedHidden =
                            if (hiddenPref) hidden else !parsed.manifest.defaultInstalled
                        val resolvedEnabled =
                            if (enabledPref) enabled else parsed.manifest.defaultInstalled
                        InstalledExtension(
                            manifest = parsed.manifest.inFirstOf(languages()),
                            source = ExtensionSource.BuiltIn(prefix),
                            enabled = resolvedEnabled,
                            hidden = resolvedHidden,
                            sourceRepo = repo,
                            track = trackOf(id),
                        )
                    }
                    is ManifestResult.Err -> {
                        logger.log(ExtensionLogEvent.LOAD_FAILED, id)
                        null
                    }
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    fun listUser(): List<InstalledExtension> {
        val dirs =
            rootDir.listFiles()?.filter { it.isDirectory && !it.name.startsWith(".") }
                ?: return emptyList()
        return dirs
            .mapNotNull { dir ->
                val dirId = dir.name
                val enabled = prefs.getBoolean(enabledKey(dirId), true)
                val hidden = prefs.getBoolean(hiddenKey(dirId), false)
                val repo = prefs.getString(repoKey(dirId), null)?.let { currentRepo(dirId, it) }
                val manifestFile = File(dir, "manifest.lua")
                if (!manifestFile.isFile) return@mapNotNull null
                val src =
                    runCatching { manifestFile.readText() }.getOrNull() ?: return@mapNotNull null
                if (!enabled) {
                    cachedManifest(prefs.getString(userMetaKey(dirId), null), src)?.let { cached ->
                        return@mapNotNull InstalledExtension(
                            manifest = cached.inFirstOf(languages()),
                            source = ExtensionSource.User(dir),
                            enabled = false,
                            hidden = hidden,
                            sourceRepo = repo,
                            track = trackOf(dirId),
                        )
                    }
                }
                when (val parsed = ManifestLoader.load(src)) {
                    is ManifestResult.Ok -> {
                        val id = parsed.manifest.id.value
                        cacheManifest(userMetaKey(dirId), parsed.manifest, src)
                        InstalledExtension(
                            manifest = parsed.manifest.inFirstOf(languages()),
                            source = ExtensionSource.User(dir),
                            enabled = prefs.getBoolean(enabledKey(id), true),
                            hidden = prefs.getBoolean(hiddenKey(id), false),
                            sourceRepo =
                                prefs.getString(repoKey(id), null)?.let { currentRepo(id, it) }
                                    ?: repo,
                            track = trackOf(id),
                        )
                    }
                    is ManifestResult.Err -> null
                }
            }
            .sortedBy { it.manifest.name.lowercase() }
    }

    /**
     * Merges built-in APK assets and user-installed extensions by [ExtensionId] so the newest
     * version always wins (whether bundled in the APK or downloaded from GitHub).
     */
    fun listEffective(): List<InstalledExtension> = newestOf(listBuiltIn(), listUser())

    private fun trackOf(id: String): ExtensionTrack =
        prefs.getString(headKey(id), null)?.let(ExtensionTrack.Head::decoded)
            ?: ExtensionTrack.Releases

    fun isEnabled(id: ExtensionId): Boolean = prefs.getBoolean(enabledKey(id.value), true)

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
        sourceRepo: String? = null,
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
        val staging = File(rootDir, ".installing-${manifest.id.value}")
        staging.deleteRecursively()
        if (!staging.mkdirs()) return InstallResult.Err("cannot create staging directory")
        return runCatching {
                files.forEach { (relPath, data) ->
                    val out = File(staging, relPath)
                    out.parentFile?.mkdirs()
                    out.writeBytes(data)
                }
                val dest = File(rootDir, manifest.id.value)
                dest.deleteRecursively()
                if (!staging.renameTo(dest)) {
                    staging.deleteRecursively()
                    return@runCatching InstallResult.Err("cannot finalize extension directory")
                }
                prefs.edit {
                    putBoolean(enabledKey(manifest.id.value), true)
                    putBoolean(hiddenKey(manifest.id.value), false)
                    if (!sourceRepo.isNullOrBlank()) {
                        putString(repoKey(manifest.id.value), sourceRepo)
                    }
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

    fun uninstall(id: ExtensionId): Boolean {
        val dir = File(rootDir, id.value)
        val removed = !dir.exists() || dir.deleteRecursively()
        if (removed) {
            prefs.edit {
                remove(enabledKey(id.value))
                remove(hiddenKey(id.value))
                remove(userMetaKey(id.value))
                remove(repoKey(id.value))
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

    private fun repoKey(id: String): String = "repo_$id"

    private fun headKey(id: String): String = "head_$id"

    companion object {
        const val OFFICIAL_REPO = "kasimeka/kirizuku-extensions"

        /**
         * The official extensions with a repository of their own, by id; [OFFICIAL_REPO] had them
         * before.
         */
        val OWN_REPOS: Map<String, String> = mapOf("files" to "kasimeka/kiri-files")

        private const val PREFS_NAME = "lua_extensions"
        private const val EXTENSIONS_DIR = "extensions"
        private const val ARCHIVE_MIB_MAX = 8
        const val ARCHIVE_BYTES_MAX = ARCHIVE_MIB_MAX * 1024 * 1024
        private const val UNPACKED_BYTES_MAX = 16 * 1024 * 1024
        private const val FILE_BYTES_MAX = 1024 * 1024
        private const val ENTRIES_MAX = 256
        private const val STREAM_BUFFER_BYTES = 8 * 1024

        /** Where updates of extension [id] come from, when it was installed from [recorded]. */
        fun currentRepo(id: String, recorded: String): String =
            if (recorded.equals(OFFICIAL_REPO, ignoreCase = true)) OWN_REPOS[id] ?: recorded
            else recorded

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
                    .put("hasUi", manifest.hasUi)
                    .put("defaultInstalled", manifest.defaultInstalled)
                    .put("capabilities", JSONArray(manifest.capabilities.map { it.id }))
                    .put(
                        "hooks",
                        JSONObject()
                            .put("isSupported", manifest.hooks.isSupported)
                            .put("isActive", manifest.hooks.isActive)
                            .put("switch", manifest.hooks.switch)
                            .put("onServerStart", manifest.hooks.onServerStart)
                            .put("onShortcut", manifest.hooks.onShortcut),
                    )
                    .put("app", manifest.app?.toJson())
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
                                onServerStart = hooksObj.optBoolean("onServerStart", false),
                                onShortcut = hooksObj.optBoolean("onShortcut", false),
                            ),
                        hasUi = obj.optBoolean("hasUi", true),
                        defaultInstalled = obj.optBoolean("defaultInstalled", true),
                        app = obj.optJSONObject("app")?.let(ExtensionApp::fromJson),
                        translations = ManifestText.allFromJson(obj.optJSONObject("translations")),
                    )
                }
                .getOrNull()
        }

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
