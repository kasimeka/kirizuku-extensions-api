package moe.shizuku.manager.ext.api

import java.io.FileNotFoundException
import java.nio.file.AccessDeniedException
import moe.shizuku.manager.ext.vm.LuaValue

/**
 * Why a public call did not work, for an extension to act on; the message beside it is for people.
 */
enum class ApiErrorCode(val wire: String) {
    /** The user, or a rule of this app, said no. */
    DENIED("denied"),
    /** It needs Shizuku, which is not running. */
    UNAVAILABLE("unavailable"),
    /** This device, Android version or file type has no such thing. */
    UNSUPPORTED("unsupported"),
    /** An argument is missing, of the wrong type or out of bounds. */
    INVALID("invalid"),
    NOT_FOUND("not_found"),
    EXISTS("exists"),
    TOO_LARGE("too_large"),
    /** Too much of it runs already. */
    BUSY("busy"),
    /** Another extension holds it; the error names it as `holder`. */
    IN_USE("in_use"),
    /** It was tried and did not work. */
    FAILED("failed"),
}

open class ApiException(
    val code: ApiErrorCode,
    override val message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** @param holder the name of the extension that has it. */
class InUseException(val holder: String, message: String) :
    ApiException(ApiErrorCode.IN_USE, message)

fun refuse(code: ApiErrorCode, message: String): Nothing = throw ApiException(code, message)

/**
 * The one shape of every answer: `{ ok = true, value }` or `{ ok = false, error = { code, message }
 * }`.
 */
object ApiResult {
    fun ok(value: LuaValue): LuaValue =
        record("ok" to true.lua(), "value" to value.takeUnless { it is LuaValue.Nil })

    fun error(code: ApiErrorCode, message: String): LuaValue = error(code, message, holder = null)

    fun error(refusal: ApiException): LuaValue =
        error(refusal.code, refusal.message, (refusal as? InUseException)?.holder)

    @PublishedApi
    internal fun error(code: ApiErrorCode, message: String, holder: String?): LuaValue =
        record(
            "ok" to false.lua(),
            "error" to
                record(
                    "code" to code.wire.lua(),
                    "message" to message.lua(),
                    "holder" to holder?.lua(),
                ),
        )

    @Suppress(
        "TooGenericExceptionCaught"
    ) // Whatever stops a host call is an answer, never a crash of the extension.
    inline fun of(call: () -> LuaValue): LuaValue =
        try {
            ok(call())
        } catch (e: ApiException) {
            error(e)
        } catch (e: FileNotFoundException) {
            error(ApiErrorCode.NOT_FOUND, e.message ?: "not found")
        } catch (e: AccessDeniedException) {
            error(ApiErrorCode.DENIED, e.message ?: "not allowed")
        } catch (e: Exception) {
            error(ApiErrorCode.FAILED, e.message ?: e.javaClass.simpleName)
        }
}

fun Boolean.lua(): LuaValue = LuaValue.Bool(this)

fun Int.lua(): LuaValue = LuaValue.of(this)

fun Long.lua(): LuaValue = LuaValue.of(this)

fun Double.lua(): LuaValue = LuaValue.of(this)

fun String.lua(): LuaValue = LuaValue.Str(this)

fun <T> Iterable<T>.lua(encode: (T) -> LuaValue): LuaValue = LuaValue.Array(map(encode))

/** A table without the fields that are null: absent in Lua, not a placeholder. */
fun record(vararg fields: Pair<String, LuaValue?>): LuaValue = record(fields.asList())

fun record(fields: List<Pair<String, LuaValue?>>): LuaValue =
    LuaValue.MapVal(
        buildMap { fields.forEach { (name, value) -> if (value != null) put(name, value) } }
    )
