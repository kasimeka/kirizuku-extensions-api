package moe.shizuku.manager.ext.manifest

import java.text.Normalizer
import java.util.Locale
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.json.JSONArray
import org.json.JSONObject

/** How another app hands a file over. */
enum class OpenAction(val wire: String) {
    VIEW("view"),
    SHARE("share"),
    INSTALL("install"),
}

/**
 * One entry of Android's "open with" list: [label] is what the user reads there,
 * [ExtensionApp.NAME_PREFIX] included.
 */
data class FileHandler(
    val label: String,
    val actions: Set<OpenAction>,
    val mimeTypes: Set<String>,
    /**
     * Without the dot and in lower case; they decide where the type only says that it is some file.
     */
    val extensions: Set<String>,
) {
    fun accepts(action: OpenAction, mimeType: String?, fileName: String?): Boolean {
        if (action !in actions) return false
        val matching = mimeTypes.filter { covers(it, mimeType ?: GENERIC_TYPE) }
        return matching.any { it !in ANY_FILE_TYPES } || matching.isNotEmpty() && nameFits(fileName)
    }

    private fun nameFits(fileName: String?): Boolean =
        extensions.isEmpty() ||
            fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT) in extensions

    private fun covers(pattern: String, type: String): Boolean =
        pattern == ANY_TYPE ||
            pattern == type ||
            pattern.endsWith("/*") && type.startsWith(pattern.removeSuffix("*"))

    private companion object {
        const val ANY_TYPE = "*/*"
        const val GENERIC_TYPE = "application/octet-stream"
        val ANY_FILE_TYPES = setOf(ANY_TYPE, GENERIC_TYPE)
    }
}

/**
 * What an extension is outside the app that runs it. [name] is what the user reads, [NAME_PREFIX]
 * included.
 */
data class ExtensionApp(
    val name: String,
    val icon: String,
    /** Whether it has an entry among the user's apps, and not only in "open with". */
    val launcher: Boolean,
    val opens: List<FileHandler>,
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("name", name)
            .put("icon", icon)
            .put("launcher", launcher)
            .put(
                "opens",
                JSONArray(
                    opens.map { handler ->
                        JSONObject()
                            .put("label", handler.label)
                            .put("actions", JSONArray(handler.actions.map { it.wire }))
                            .put("mime_types", JSONArray(handler.mimeTypes))
                            .put("extensions", JSONArray(handler.extensions))
                    }
                ),
            )

    companion object {
        /**
         * Before every name an extension registers, so that the user can tell where it comes from.
         */
        const val NAME_PREFIX = "kiri "

        /** Of the name as registered, without [NAME_PREFIX]. */
        const val NAME_LEN_MAX = 30
        const val HANDLERS_MAX = 8
        const val PATTERNS_MAX = 16
        private const val EXTENSION_LEN_MAX = 16

        private val MIME = Regex("[a-z0-9.+*-]{1,64}/[a-z0-9.+*-]{1,96}")
        private val EXTENSION = Regex("[a-z0-9_-]{1,$EXTENSION_LEN_MAX}")

        internal sealed interface Parsed {
            data class Ok(val app: ExtensionApp) : Parsed

            data class Err(val reason: String) : Parsed
        }

        internal fun parse(raw: LuaValue, defaultIcon: String): Parsed =
            try {
                val map = raw.asMapOrNull() ?: refuse("manifest.app must be a table")
                val opens =
                    map["opens"].list("manifest.app.opens", HANDLERS_MAX).map(::parseHandler)
                val launcher = map["launcher"].asBoolOrNull() ?: true
                if (!launcher && opens.isEmpty()) refuse("manifest.app needs 'launcher' or 'opens'")
                Parsed.Ok(
                    ExtensionApp(
                        name = map["name"].label("manifest.app.name"),
                        icon = map["icon"].asStrOrNull()?.trim()?.ifEmpty { null } ?: defaultIcon,
                        launcher = launcher,
                        opens = opens,
                    )
                )
            } catch (e: Refused) {
                Parsed.Err(e.reason)
            }

        internal fun fromJson(json: JSONObject): ExtensionApp =
            ExtensionApp(
                name = json.getString("name"),
                icon = json.getString("icon"),
                launcher = json.getBoolean("launcher"),
                opens =
                    json.getJSONArray("opens").let { all ->
                        List(all.length()) { index ->
                            val handler = all.getJSONObject(index)
                            FileHandler(
                                label = handler.getString("label"),
                                actions =
                                    handler.texts("actions").mapTo(mutableSetOf()) { wire ->
                                        OpenAction.entries.first { it.wire == wire }
                                    },
                                mimeTypes = handler.texts("mime_types").toSet(),
                                extensions = handler.texts("extensions").toSet(),
                            )
                        }
                    },
            )

        private fun parseHandler(raw: LuaValue): FileHandler {
            val at = "manifest.app.opens"
            val map = raw.asMapOrNull() ?: refuse("$at must have tables")
            val actions =
                map["actions"]
                    .texts("$at.actions")
                    .map { wire ->
                        OpenAction.entries.firstOrNull { it.wire == wire }
                            ?: refuse(
                                "$at.actions: '$wire' is not one of ${OpenAction.entries.map { it.wire }}"
                            )
                    }
                    .ifEmpty { listOf(OpenAction.VIEW) }
            val mimeTypes = map["mime_types"].texts("$at.mime_types")
            if (mimeTypes.isEmpty()) refuse("$at.mime_types must name at least one type")
            mimeTypes
                .firstOrNull { !MIME.matches(it) }
                ?.let { refuse("$at.mime_types: '$it' is not a type") }
            val extensions = map["extensions"].texts("$at.extensions")
            extensions
                .firstOrNull { !EXTENSION.matches(it) }
                ?.let {
                    refuse(
                        "$at.extensions: '$it' is not a file ending in lower case, without its dot"
                    )
                }
            return FileHandler(
                label = map["label"].label("$at.label"),
                actions = actions.toSet(),
                mimeTypes = mimeTypes.toSet(),
                extensions = extensions.toSet(),
            )
        }

        private fun LuaValue?.label(what: String): String {
            val text = asStrOrNull()?.trim().orEmpty()
            if (text.length !in 1..NAME_LEN_MAX) refuse("$what must be 1..$NAME_LEN_MAX characters")
            val shown = NAME_PREFIX + text
            if (HostName.isTakenBy(text) || HostName.isTakenBy(shown)) {
                refuse("$what: '$text' is the name of the app itself")
            }
            return shown
        }

        private fun LuaValue?.list(what: String, max: Int): List<LuaValue> {
            if (this == null || this is LuaValue.Nil) return emptyList()
            // An empty Lua table has no telling whether it is a list.
            val items =
                asArrayOrNull()
                    ?: if (asMapOrNull()?.isEmpty() == true) emptyList()
                    else refuse("$what must be a list")
            if (items.size > max) refuse("$what has more than $max entries")
            return items
        }

        private fun LuaValue?.texts(what: String): List<String> =
            list(what, PATTERNS_MAX).map { it.asStrOrNull() ?: refuse("$what must have strings") }

        private fun JSONObject.texts(key: String): List<String> =
            getJSONArray(key).let { all -> List(all.length(), all::getString) }

        private class Refused(val reason: String) : Exception(reason)

        private fun refuse(reason: String): Nothing = throw Refused(reason)
    }
}

/** The names that an extension cannot go by, so that nobody takes it for the app that runs it. */
internal object HostName {
    private val NAMES = setOf("kirizuku", "shizuku")
    private val NEITHER_LETTER_NOR_DIGIT = Regex("[^\\p{L}\\p{N}]")

    /** Compared without case, spaces, punctuation, accents and other marks. */
    fun isTakenBy(name: String): Boolean =
        Normalizer.normalize(name, Normalizer.Form.NFKD)
            .lowercase(Locale.ROOT)
            .replace(NEITHER_LETTER_NOR_DIGIT, "") in NAMES
}
