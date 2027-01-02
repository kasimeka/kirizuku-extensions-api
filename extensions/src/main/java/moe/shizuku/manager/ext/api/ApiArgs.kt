package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asBytesOrNull
import moe.shizuku.manager.ext.vm.asLongOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** An absolute path without `.`, `..`, empty parts or NUL, short enough for the system. */
@JvmInline
value class AbsolutePath private constructor(val value: String) {
    val name: String
        get() = value.substringAfterLast('/')

    val parent: String
        get() = value.substringBeforeLast('/').ifEmpty { "/" }

    override fun toString(): String = value

    companion object {
        const val PATH_BYTES_MAX = 4_095
        const val NAME_BYTES_MAX = 255

        fun parse(raw: String): AbsolutePath? {
            if (!raw.startsWith('/') || '\u0000' in raw || raw.toByteArray().size > PATH_BYTES_MAX)
                return null
            val parts = raw.split('/').filter { it.isNotEmpty() }
            if (parts.any { it == "." || it == ".." || it.toByteArray().size > NAME_BYTES_MAX })
                return null
            return AbsolutePath("/" + parts.joinToString("/"))
        }
    }
}

/** An Android package name. Nothing that means something to a shell gets through. */
@JvmInline
value class PackageName private constructor(val value: String) {
    override fun toString(): String = value

    companion object {
        private const val LENGTH_MAX = 255
        private val PATTERN = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")

        fun parse(raw: String): PackageName? =
            if (raw.length <= LENGTH_MAX && PATTERN.matches(raw)) PackageName(raw) else null
    }
}

/** The one table of arguments of a public call, read field by field into checked values. */
@Suppress("TooManyFunctions") // One for each kind of argument.
class ApiArgs private constructor(private val fields: Map<String, LuaValue>) {
    private fun field(name: String): LuaValue? = fields[name].takeUnless { it is LuaValue.Nil }

    private fun <T> required(name: String, value: T?): T =
        value ?: refuse(ApiErrorCode.INVALID, "'$name' is required")

    private fun <T> optional(name: String, kind: String, read: (LuaValue) -> T?): T? =
        field(name)?.let { read(it) ?: refuse(ApiErrorCode.INVALID, "'$name' must be $kind") }

    fun textOrNull(name: String, lengthMax: Int = TEXT_LENGTH_MAX): String? =
        optional(name, "text of up to $lengthMax characters") { value ->
            value.asStrOrNull()?.takeIf { it.length <= lengthMax }
        }

    fun text(name: String, lengthMax: Int = TEXT_LENGTH_MAX): String =
        required(name, textOrNull(name, lengthMax))

    fun bytesOrNull(name: String): ByteArray? =
        optional(name, "text or bytes") { value ->
            value.asBytesOrNull() ?: value.asStrOrNull()?.toByteArray()
        }

    fun flagOrNull(name: String): Boolean? = optional(name, "true or false") { it.asBoolOrNull() }

    fun flag(name: String): Boolean = required(name, flagOrNull(name))

    fun intOrNull(name: String, range: IntRange): Int? =
        optional(name, "a whole number from ${range.first} to ${range.last}") { value ->
            value
                .asLongOrNull()
                ?.takeIf { it in range.first.toLong()..range.last.toLong() }
                ?.toInt()
        }

    fun int(name: String, range: IntRange): Int = required(name, intOrNull(name, range))

    fun longOrNull(name: String): Long? = optional(name, "a whole number") { it.asLongOrNull() }

    fun <T> choiceOrNull(name: String, choices: Iterable<T>, wire: (T) -> String): T? =
        optional(name, "one of ${choices.joinToString { wire(it) }}") { value ->
            choices.firstOrNull { wire(it) == value.asStrOrNull() }
        }

    fun <T> choice(name: String, choices: Iterable<T>, wire: (T) -> String): T =
        required(name, choiceOrNull(name, choices, wire))

    fun path(name: String): AbsolutePath =
        required(
            name,
            optional(name, "an absolute path without '..'") {
                it.asStrOrNull()?.let(AbsolutePath::parse)
            },
        )

    fun packageName(name: String): PackageName =
        required(
            name,
            optional(name, "a package name") { it.asStrOrNull()?.let(PackageName::parse) },
        )

    /** One to [countMax] of them. */
    private fun <T> nonEmptyList(
        name: String,
        countMax: Int,
        kind: String,
        read: (LuaValue) -> T?,
    ): List<T> =
        required(
            name,
            optional(name, "1 to $countMax $kind") { value ->
                value
                    .asArrayOrNull()
                    ?.takeIf { it.size in 1..countMax }
                    ?.map { read(it) ?: return@optional null }
            },
        )

    fun paths(name: String, countMax: Int = PATHS_MAX): List<AbsolutePath> =
        nonEmptyList(name, countMax, "absolute paths without '..'") {
            it.asStrOrNull()?.let(AbsolutePath::parse)
        }

    fun texts(name: String, countMax: Int): List<String> =
        nonEmptyList(name, countMax, "texts") { value ->
            value.asStrOrNull()?.takeIf { it.length <= TEXT_LENGTH_MAX }
        }

    /** An empty list is refused rather than read as absent, which often means every app. */
    fun packageNamesOrNull(name: String, countMax: Int): Set<PackageName>? =
        optional(name, "1 to $countMax package names") { value ->
            value
                .asArrayOrNull()
                ?.takeIf { it.size in 1..countMax }
                ?.map { it.asStrOrNull()?.let(PackageName::parse) ?: return@optional null }
                ?.toSet()
        }

    /** At least one of [choices], each counted once. */
    fun <T> choices(name: String, choices: Collection<T>, wire: (T) -> String): Set<T> =
        nonEmptyList(name, choices.size, "of ${choices.joinToString { wire(it) }}") { value ->
                choices.firstOrNull { wire(it) == value.asStrOrNull() }
            }
            .toSet()

    /** Absent means none. */
    fun ints(name: String, countMax: Int): List<Int> =
        optional(name, "up to $countMax whole numbers") { value ->
                value
                    .asArrayOrNull()
                    ?.takeIf { it.size <= countMax }
                    ?.map {
                        it.asLongOrNull()
                            ?.takeIf { n -> n in Int.MIN_VALUE..Int.MAX_VALUE }
                            ?.toInt() ?: return@optional null
                    }
            }
            .orEmpty()

    /** Absent means none. */
    fun records(name: String, countMax: Int): List<ApiArgs> =
        optional(name, "up to $countMax tables") { value ->
                value
                    .asArrayOrNull()
                    ?.takeIf { it.size <= countMax }
                    ?.map { parse(it) ?: return@optional null }
            }
            .orEmpty()

    /** One to [countMax] settings, each written as `system/font_scale`. */
    fun settings(name: String, countMax: Int): Set<AndroidSetting> =
        nonEmptyList(name, countMax, "settings, as 'table/name'") {
                it.asStrOrNull()?.let(AndroidSetting::parse)
            }
            .toSet()

    /** As [settings], each with the text it is to have; null for one that is not to be there. */
    fun settingValues(name: String, countMax: Int): Map<AndroidSetting, String?> =
        required(
            name,
            optional(name, "1 to $countMax settings with false or a text of up to $TEXT_LENGTH_MAX") { value
                ->
                value
                    .asMapOrNull()
                    ?.takeIf { it.size in 1..countMax }
                    ?.map { (key, text) ->
                        val setting = AndroidSetting.parse(key) ?: return@optional null
                        val wanted =
                            text.asStrOrNull()?.takeIf {
                                it.length <= TEXT_LENGTH_MAX && '\u0000' !in it
                            }
                        if (wanted == null && text.asBoolOrNull() != false) return@optional null
                        setting to wanted
                    }
                    ?.toMap()
            },
        )

    fun record(name: String): ApiArgs = required(name, optional(name, "a table", ::parse))

    fun recordOrNull(name: String): ApiArgs? = optional(name, "a table", ::parse)

    fun raw(name: String): LuaValue? = field(name)

    companion object {
        const val TEXT_LENGTH_MAX = 8 * 1024
        const val PATHS_MAX = 16_384

        /** An empty Lua table arrives as an empty array. */
        fun parse(value: LuaValue): ApiArgs? =
            when {
                value is LuaValue.Nil -> ApiArgs(emptyMap())
                value.asArrayOrNull()?.isEmpty() == true -> ApiArgs(emptyMap())
                else -> value.asMapOrNull()?.let(::ApiArgs)
            }
    }
}

/** Rows [offset] until [offset] + [limit] of a list that may be longer than one answer. */
data class PageRequest(val offset: Int, val limit: Int)

/** @param rowsMax the most one answer holds, and what a call that does not say gets. */
fun ApiArgs.page(rowsMax: Int): PageRequest =
    PageRequest(
        offset = intOrNull("offset", 0..Int.MAX_VALUE) ?: 0,
        limit = intOrNull("limit", 1..rowsMax) ?: rowsMax,
    )

fun <T> List<T>.pageOf(request: PageRequest, encode: (T) -> LuaValue): LuaValue {
    val from = request.offset.coerceAtMost(size)
    val rows = subList(from, from + request.limit.coerceAtMost(size - from))
    return record("items" to rows.lua(encode), "offset" to from.lua(), "total" to size.lua())
}
