package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.api.ApiArgs
import moe.shizuku.manager.ext.api.ApiCall
import moe.shizuku.manager.ext.api.ApiCheck
import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiException
import moe.shizuku.manager.ext.api.ApiFollower
import moe.shizuku.manager.ext.api.ApiHandler
import moe.shizuku.manager.ext.api.ApiMethod
import moe.shizuku.manager.ext.api.ApiNamespace
import moe.shizuku.manager.ext.api.ApiNeeds
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.api.Followed
import moe.shizuku.manager.ext.api.refuse
import moe.shizuku.manager.ext.vm.LuaValue

/** Enforces capability grants on every host call crossing the Lua boundary. */
class CapabilityRegistry(
    private val core: CoreFunctions,
    namespaces: List<ApiNamespace> = emptyList(),
) {
    private val handlers: Map<String, ApiHandler> = buildMap {
        for (namespace in namespaces) {
            for ((name, handler) in namespace.handlers) {
                val path = "${namespace.name}.$name"
                require(path in ApiContract.methods) { "kiri.$path is not in the contract" }
                require(put(path, handler) == null) { "kiri.$path has two handlers" }
            }
        }
    }

    private val followers: Map<String, ApiFollower> = buildMap {
        for (namespace in namespaces) {
            for (name in namespace.handlers.keys) {
                val path = "${namespace.name}.$name"
                val follower = namespace.followers[name]
                require((follower != null) == ApiContract.methods.getValue(path).isFollowed) {
                    "kiri.$path is followed on one side only"
                }
                if (follower != null) put(path, follower)
            }
        }
    }

    private val needs: Map<String, ApiNeeds> = buildMap {
        for (namespace in namespaces) {
            for (name in namespace.handlers.keys) {
                val path = "${namespace.name}.$name"
                val needed = namespace.needs[name]
                val byArguments =
                    ApiContract.methods.getValue(path).needs == ApiMethod.Needs.BY_ARGUMENTS
                require((needed != null) == byArguments) {
                    "kiri.$path depends on its arguments on one side only"
                }
                if (needed != null) put(path, needed)
            }
        }
    }

    private val checks: Map<String, ApiCheck> = buildMap {
        for (namespace in namespaces) {
            for ((name, check) in namespace.checks) put("${namespace.name}.$name", check)
        }
    }

    /** The public functions this host answers. */
    val apiPaths: Set<String>
        get() = handlers.keys

    fun invokeCore(ctx: CallContext, method: String, args: LuaValue): LuaValue =
        core.invoke(ctx, method, args)

    /**
     * The function behind [path] when this extension may call it at all: a mistake in the extension
     * otherwise.
     */
    fun apiMethod(ctx: CallContext, path: String): ApiMethod {
        val method = ApiContract.methods[path]
        if (method == null) throw SecurityException("unknown function: kiri.$path")
        if (!method.isOpenTo(ctx.granted)) {
            throw SecurityException(
                "kiri.$path needs '${method.capability.id}' in the manifest's capabilities"
            )
        }
        return method
    }

    /**
     * What the user has to have allowed before this call is made: nothing for one whose declaration
     * is enough. Throws [ApiException] for a call that this extension cannot make with these
     * arguments, whatever the user says.
     */
    fun prompts(ctx: CallContext, path: String, args: LuaValue): Set<Capability> {
        val method = apiMethod(ctx, path)
        checks[path]?.invoke(call(ctx, path, args))
        val needed =
            when (method.needs) {
                ApiMethod.Needs.ANY -> setOf(method.capability)
                ApiMethod.Needs.BY_ARGUMENTS -> neededNow(ctx, path, args)
            }
        return when (method.gate) {
            ApiMethod.Gate.DECLARED -> emptySet()
            ApiMethod.Gate.PROMPTED -> needed
        }
    }

    private fun neededNow(ctx: CallContext, path: String, args: LuaValue): Set<Capability> {
        val needed = needs[path] ?: return emptySet()
        val capabilities = call(ctx, path, args).needed()
        val undeclared = capabilities - ctx.granted
        if (undeclared.isNotEmpty()) {
            refuse(
                ApiErrorCode.DENIED,
                "with these arguments kiri.$path needs " +
                    undeclared.joinToString(" and ") { "'${it.id}'" } +
                    " in the manifest's capabilities",
            )
        }
        return capabilities
    }

    /** What the call reads from; null when it cannot be followed or there is no such thing. */
    fun followed(ctx: CallContext, path: String, args: LuaValue): Followed? {
        apiMethod(ctx, path)
        val fields = ApiArgs.parse(args) ?: return null
        return try {
            followers[path]?.invoke(ApiCall(ctx, fields))
        } catch (_: ApiException) {
            null
        }
    }

    /**
     * The answer to a call whose prompt, if it has one, is settled: `{ ok = true }` or `{ ok =
     * false }`.
     */
    fun invokeApi(ctx: CallContext, path: String, args: LuaValue): LuaValue {
        apiMethod(ctx, path)
        return ApiResult.of {
            val handler =
                handlers[path]
                    ?: refuse(ApiErrorCode.UNSUPPORTED, "this app does not have kiri.$path")
            call(ctx, path, args).handler()
        }
    }

    private fun call(ctx: CallContext, path: String, args: LuaValue): ApiCall {
        val fields =
            ApiArgs.parse(args) ?: refuse(ApiErrorCode.INVALID, "kiri.$path takes one table")
        return ApiCall(ctx, fields)
    }
}
