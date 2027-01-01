package moe.shizuku.manager.ext.api

import java.io.InputStream
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.vm.LuaValue

/** A call that has its capability and grant: who makes it, and with what. */
class ApiCall(val context: CallContext, val args: ApiArgs) {
    /** Who may see and cancel what this call starts. */
    val owner: String
        get() = context.extensionId.value

    /** A URI only as the user's own pick: this app can open far more than the extension should. */
    fun pickedUri(name: String): String {
        val uri = args.text(name)
        return if (uri in context.pickedUris) uri
        else refuse(ApiErrorCode.DENIED, "'$name' was not picked by the user")
    }

    /**
     * One page of a list that takes a while to make, which [name] tells from the extension's
     * others.
     */
    fun <T> paged(
        name: String,
        rowsMax: Int,
        make: () -> List<T>,
        encode: (T) -> LuaValue,
    ): LuaValue {
        val request = args.page(rowsMax)
        return context.lists.read(name, request, make).pageOf(request, encode)
    }

    /** What is to be written: a `stream`, or `bytes` that Lua has itself. The caller closes it. */
    fun source(): InputStream {
        val bytes = args.bytesOrNull("bytes")
        return if (bytes == null) stream("stream") else bytes.inputStream()
    }

    /** The number by which Lua knows [stream], which is closed when there are too many. */
    fun handOver(stream: InputStream): Int =
        context.streams.add(stream)
            ?: refuse(ApiErrorCode.BUSY, "${ByteStreams.OPEN_MAX} streams are open already")

    /** Whoever calls it reads the stream and closes it. */
    fun stream(name: String): InputStream =
        context.streams.take(args.int(name, 1..Int.MAX_VALUE))
            ?: refuse(ApiErrorCode.NOT_FOUND, "'$name' was read or closed already")
}

typealias ApiHandler = ApiCall.() -> LuaValue

/**
 * What a call reads from, or null when there is no such thing, which the function's handler then
 * says.
 */
typealias ApiFollower = ApiCall.() -> Followed?

/** Which capabilities a call needs, for a function where its arguments decide that. */
typealias ApiNeeds = ApiCall.() -> Set<Capability>

/** Throws [ApiException] while a call can come to nothing, whatever the user allows. */
typealias ApiCheck = ApiCall.() -> Unit

/**
 * The host's side of one or more functions of `kiri.<name>`; each answers with its value or throws
 * [ApiException].
 */
class ApiNamespace(
    val name: String,
    val handlers: Map<String, ApiHandler>,
    val followers: Map<String, ApiFollower> = emptyMap(),
    val needs: Map<String, ApiNeeds>,
    val checks: Map<String, ApiCheck>,
)

class ApiNamespaceBuilder {
    internal val handlers = mutableMapOf<String, ApiHandler>()
    internal val followers = mutableMapOf<String, ApiFollower>()
    internal val needs = mutableMapOf<String, ApiNeeds>()
    internal val checks = mutableMapOf<String, ApiCheck>()

    fun on(method: String, handler: ApiHandler) {
        check(handlers.put(method, handler) == null) { "'$method' has two handlers" }
    }

    /** As [on], for a function that [check] refuses before the user is asked, and again after. */
    fun onChecked(method: String, check: ApiCheck, handler: ApiHandler) {
        on(method) {
            check()
            handler()
        }
        checks[method] = check
    }

    /** As [on], for a function that `kiri.follow` takes. */
    fun onFollowed(method: String, followed: ApiFollower, handler: ApiHandler) {
        on(method, handler)
        followers[method] = followed
    }

    /** As [on], for a function whose arguments decide which of its capabilities it needs. */
    fun onNeeding(method: String, needed: ApiNeeds, handler: ApiHandler) {
        on(method, handler)
        needs[method] = needed
    }
}

fun apiNamespace(name: String, fill: ApiNamespaceBuilder.() -> Unit): ApiNamespace =
    ApiNamespaceBuilder().apply(fill).let {
        ApiNamespace(name, it.handlers, it.followers, it.needs, it.checks)
    }
