package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.json.JSONArray
import org.json.JSONObject

/** What an extension is called and said to do, in one language. */
data class ManifestText(
    val name: String,
    val description: String,
    val introduction: List<String> = emptyList(),
    /** The names of its notification channels, by id. */
    val channels: Map<String, String> = emptyMap(),
) {
    fun toJson(): JSONObject =
        JSONObject()
            .put("name", name)
            .put("description", description)
            .put("introduction", JSONArray(introduction))
            .put("channels", JSONObject(channels))

    sealed interface Parsed {
        data class Ok(val translations: Map<String, ManifestText>) : Parsed

        data class Err(val reason: String) : Parsed
    }

    companion object {
        const val NAME_LEN_MAX = 64
        const val DESC_LEN_MAX = 256
        private const val TRANSLATIONS_MAX = 64
        private const val INTRODUCTION_LINES_MAX = 8
        private const val INTRODUCTION_LINE_LEN_MAX = 200
        private val LANGUAGE = Regex("[a-z]{2,3}(-[A-Z][a-z]{3})?(-([A-Z]{2}|[0-9]{3}))?")

        fun nameOf(raw: LuaValue?): String? =
            raw.asStrOrNull()?.trim()?.takeIf { it.length in 1..NAME_LEN_MAX }

        /** Null for something else than a few short lines. */
        fun introductionOf(raw: LuaValue?): List<String>? {
            if (raw == null || raw is LuaValue.Nil) return emptyList()
            val lines = raw.asArrayOrNull()?.map { it.asStrOrNull()?.trim().orEmpty() }
            return lines?.takeIf { all ->
                all.size in 1..INTRODUCTION_LINES_MAX &&
                    all.all { it.length in 1..INTRODUCTION_LINE_LEN_MAX }
            }
        }

        private fun channelNamesOf(raw: LuaValue?): Map<String, String> =
            raw.asMapOrNull().orEmpty().mapNotNull { (id, name) -> nameOf(name)?.let { id to it } }.toMap()

        /**
         * The `translations` table of a manifest, by language tag; what one of them leaves out is
         * as in [usual].
         */
        fun parseAll(raw: LuaValue?, usual: ManifestText): Parsed {
            if (raw == null || raw is LuaValue.Nil) return Parsed.Ok(emptyMap())
            val tables =
                raw.asMapOrNull() ?: return Parsed.Err("manifest.translations must be a table")
            if (tables.size > TRANSLATIONS_MAX)
                return Parsed.Err("manifest.translations exceeds $TRANSLATIONS_MAX")
            return Parsed.Ok(
                tables.mapValues { (language, value) ->
                    val fields = value.asMapOrNull()
                    if (fields == null || !LANGUAGE.matches(language)) {
                        return Parsed.Err(
                            "manifest.translations: '$language' must be a language tag with a table"
                        )
                    }
                    val name =
                        if ("name" in fields) {
                            nameOf(fields["name"])
                                ?: return Parsed.Err(
                                    "the name for $language must be 1..$NAME_LEN_MAX characters"
                                )
                        } else {
                            usual.name
                        }
                    if (HostName.isTakenBy(name))
                        return Parsed.Err("'$name' is the name of the app itself")
                    ManifestText(
                        name = name,
                        description =
                            fields["description"].asStrOrNull()?.trim()?.take(DESC_LEN_MAX)
                                ?: usual.description,
                        introduction =
                            introductionOf(fields["introduction"])?.ifEmpty { usual.introduction }
                                ?: return Parsed.Err("the introduction for $language must be a few short lines"),
                        channels = usual.channels + channelNamesOf(fields["channels"]),
                    )
                }
            )
        }

        /**
         * The one for the first of [languages] that there is one for. [usual] counts as English, so
         * that who reads English before Chinese is not given the Chinese.
         */
        fun choose(
            languages: List<String>,
            usual: ManifestText,
            translations: Map<String, ManifestText>,
        ): ManifestText =
            languages.firstOrNull { it in translations || it == "en" }?.let(translations::get)
                ?: usual

        /** Reads what [toJson] wrote for each language, as an index of extensions has it too. */
        fun allFromJson(json: JSONObject?): Map<String, ManifestText> =
            json?.keys()?.asSequence().orEmpty().associateWith { language ->
                val text = requireNotNull(json).getJSONObject(language)
                ManifestText(
                    text.getString("name"),
                    text.getString("description"),
                    text.optJSONArray("introduction")?.let { lines -> (0..<lines.length()).map(lines::getString) }.orEmpty(),
                    text.optJSONObject("channels")?.let { all -> all.keys().asSequence().associateWith(all::getString) }.orEmpty(),
                )
            }
    }
}
