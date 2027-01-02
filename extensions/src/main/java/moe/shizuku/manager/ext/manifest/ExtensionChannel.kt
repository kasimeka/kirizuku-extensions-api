package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * A kind of notification that an extension shows, which the user can switch off in Android's
 * settings by itself.
 */
data class ExtensionChannel(val id: String, val name: String, val urgency: Urgency) {
    enum class Urgency(val wire: String) {
        /** Comes up over the screen. */
        HIGH("high"),
        NORMAL("normal"),
        LOW("low"),
    }

    fun toJson(): JSONObject =
        JSONObject().put("id", id).put("name", name).put("urgency", urgency.wire)

    companion object {
        const val CHANNELS_MAX = 8
        private val ID = Regex("[a-z0-9_]{1,32}")

        /** Null for a list that is not one of channels. */
        fun parseAll(raw: LuaValue?): List<ExtensionChannel>? {
            if (raw == null || raw is LuaValue.Nil) return emptyList()
            val channels =
                raw.asArrayOrNull()?.takeIf { it.size in 1..CHANNELS_MAX }?.map { parse(it) ?: return null }
            return channels?.takeIf { all -> all.distinctBy { it.id }.size == all.size }
        }

        private fun parse(raw: LuaValue): ExtensionChannel? {
            val fields = raw.asMapOrNull() ?: return null
            val id = fields["id"].asStrOrNull()?.takeIf(ID::matches)
            val name = ManifestText.nameOf(fields["name"])
            val urgency =
                (fields["urgency"].asStrOrNull() ?: Urgency.NORMAL.wire).let { wire ->
                    Urgency.entries.firstOrNull { it.wire == wire }
                }
            return if (id == null || name == null || urgency == null) null
            else ExtensionChannel(id, name, urgency)
        }

        fun allFromJson(json: JSONArray): List<ExtensionChannel> =
            (0..<json.length()).map(json::getJSONObject).map { one ->
                ExtensionChannel(
                    one.getString("id"),
                    one.getString("name"),
                    Urgency.entries.first { it.wire == one.getString("urgency") },
                )
            }
    }
}
