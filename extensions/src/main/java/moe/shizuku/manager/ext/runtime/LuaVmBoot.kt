package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiException
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.cap.ExtensionPermissions
import moe.shizuku.manager.ext.cap.PermissionLevel
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.vm.LuaError
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.LuaVm
import moe.shizuku.manager.ext.vm.asStrOrNull

/**
 * Shared VM bootstrap and capability/module host-call dispatch for interactive and headless
 * runtimes.
 */
internal object LuaVmBoot {
    const val REQUIRE_SLICE = "_require"

    fun hostCall(
        callContext: CallContext,
        capabilities: CapabilityRegistry,
        permissions: ExtensionPermissions?,
        moduleLoader: (String) -> String?,
        permissionHint: String = "",
        /** For a screen, which stands still while a call outside `kiri.spawn` is made. */
        isScreen: Boolean = false,
    ): (String, String, LuaValue) -> LuaValue = { slice, method, args ->
        if (slice == REQUIRE_SLICE && method == "load") {
            val name =
                args.asStrOrNull() ?: throw IllegalArgumentException("require expects a string")
            val source =
                moduleLoader(name) ?: throw IllegalArgumentException("module not found: $name")
            LuaValue.Str(source)
        } else if (isScreen && isWaiting(slice, method)) {
            throw IllegalStateException(ApiContract.waitError(method))
        } else if (slice == ApiContract.SLICE) {
            // Read before the answers are, which then hold for this level at least.
            val level = permissions?.serverLevel?.invoke() ?: PermissionLevel.ADB
            val context = callContext.copy(level = level)
            val refusal = refusal(capabilities, context, permissions, method, args)
            when (refusal) {
                null -> capabilities.invokeApi(context, method, args)
                else ->
                    ApiResult.error(
                        refusal.code,
                        refusal.message + permissionHint.takeIf { refusal is Unasked }.orEmpty(),
                    )
            }
        } else if (slice == CoreFunctions.SLICE) {
            capabilities.invokeCore(callContext, method, args)
        } else {
            throw SecurityException("unknown slice: $slice")
        }
    }

    /** A server with more power came between the answer and the call. */
    const val ROOT_SINCE = "Shizuku runs as root since this was allowed"

    private val CORE_WAITS = setOf("read_uri", "write_uri", "open_uri", "read_stream")

    private fun isWaiting(slice: String, method: String): Boolean =
        if (slice == ApiContract.SLICE) ApiContract.methods[method]?.isInstant == false
        else method in CORE_WAITS

    /** Allowed by the manifest, but the user has yet to say so. */
    private class Unasked(capability: Capability) :
        ApiException(ApiErrorCode.DENIED, "permission required for '${capability.id}'")

    /** Why the call cannot be made without asking the user; null when it can. */
    private fun refusal(
        capabilities: CapabilityRegistry,
        callContext: CallContext,
        permissions: ExtensionPermissions?,
        method: String,
        args: LuaValue,
    ): ApiException? =
        try {
            val asked = capabilities.prompts(callContext, method, args)
            val level = callContext.level
            val unasked =
                asked.firstOrNull {
                    permissions?.check(callContext.extensionId, it, level) == false
                }
            when {
                unasked != null -> Unasked(unasked)
                asked.isNotEmpty() && permissions != null && permissions.serverLevel() > level ->
                    ApiException(ApiErrorCode.DENIED, ROOT_SINCE)
                else -> null
            }
        } catch (e: ApiException) {
            e
        }

    fun boot(
        vm: LuaVm,
        manifest: ExtensionManifest,
        preludeSource: String,
        entrySource: String,
        hostCall: (String, String, LuaValue) -> LuaValue,
    ): LuaError? {
        when (val prelude = vm.loadChunk("_prelude.lua", preludeSource)) {
            is LuaResult.Err -> return prelude.error
            is LuaResult.Ok -> Unit
        }
        when (val installed = vm.loadChunk("_api", ApiContract.luaInstall())) {
            is LuaResult.Err -> return installed.error
            is LuaResult.Ok -> Unit
        }
        val wrapper =
            "function __kiri_boot()\n  kiri._register((function()\n$entrySource\nend)())\nend"
        when (val entry = vm.loadChunk(manifest.entry, wrapper)) {
            is LuaResult.Err -> return entry.error
            is LuaResult.Ok -> Unit
        }
        when (val booted = vm.call("__kiri_boot", hostCall = hostCall)) {
            is LuaResult.Err -> return booted.error
            is LuaResult.Ok -> Unit
        }
        return null
    }
}
