package moe.shizuku.manager.ext.api

import moe.shizuku.manager.ext.cap.CallContext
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
}

typealias ApiHandler = ApiCall.() -> LuaValue

/**
 * The host's side of one or more functions of `kiri.<name>`; each answers with its value or throws
 * [ApiException].
 */
class ApiNamespace(val name: String, val handlers: Map<String, ApiHandler>)

class ApiNamespaceBuilder {
    internal val handlers = mutableMapOf<String, ApiHandler>()

    fun on(method: String, handler: ApiHandler) {
        check(handlers.put(method, handler) == null) { "'$method' has two handlers" }
    }
}

fun apiNamespace(name: String, fill: ApiNamespaceBuilder.() -> Unit): ApiNamespace =
    ApiNamespace(name, ApiNamespaceBuilder().apply(fill).handlers)
