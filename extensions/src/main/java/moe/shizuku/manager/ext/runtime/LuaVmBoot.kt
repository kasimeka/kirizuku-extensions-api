package moe.shizuku.manager.ext.runtime

import moe.shizuku.manager.ext.api.ApiContract
import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiMethod
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.cap.CallContext
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.cap.ExtensionPermissions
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
    fun hostCall(
        callContext: CallContext,
        capabilities: CapabilityRegistry,
        permissions: ExtensionPermissions?,
        moduleLoader: (String) -> String?,
        permissionHint: String = "",
    ): (String, String, LuaValue) -> LuaValue = { slice, method, args ->
        if (slice == "_require" && method == "load") {
            val name =
                args.asStrOrNull() ?: throw IllegalArgumentException("require expects a string")
            val source =
                moduleLoader(name) ?: throw IllegalArgumentException("module not found: $name")
            LuaValue.Str(source)
        } else if (slice == ApiContract.SLICE) {
            val wanted = capabilities.apiMethod(callContext, method)
            if (isGranted(wanted, callContext, permissions)) {
                capabilities.invokeApi(callContext, method, args)
            } else {
                ApiResult.error(
                    ApiErrorCode.DENIED,
                    "permission required for '${wanted.capability.id}'$permissionHint",
                )
            }
        } else if (slice == CoreFunctions.SLICE) {
            capabilities.invokeCore(callContext, method, args)
        } else {
            throw SecurityException("unknown slice: $slice")
        }
    }

    /** Whether the call needs no prompt, or no longer one. */
    private fun isGranted(
        method: ApiMethod,
        callContext: CallContext,
        permissions: ExtensionPermissions?,
    ): Boolean =
        method.gate == ApiMethod.Gate.DECLARED ||
            permissions == null ||
            permissions.check(callContext.extensionId, method.capability)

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
