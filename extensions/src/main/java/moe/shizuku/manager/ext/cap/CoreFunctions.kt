package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.api.ByteStreams
import moe.shizuku.manager.ext.api.KeptLists
import moe.shizuku.manager.ext.api.PickedUris
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue

data class CallContext(
    val extensionId: ExtensionId,
    val granted: Set<Capability>,
    val pickedUris: PickedUris = PickedUris(),
    val streams: ByteStreams = ByteStreams(),
    val lists: KeptLists = KeptLists(),
    /** False for a hook: nobody need be there who asked for what it does. */
    val hasScreen: Boolean = true,
    /** What the user allowed the call for, which a server with more power must not do. */
    val level: PermissionLevel = PermissionLevel.ADB,
)

/** What stands behind the functions directly on `kiri`, which need no capability. */
fun interface CoreFunctions {
    fun invoke(ctx: CallContext, method: String, args: LuaValue): LuaValue

    companion object {
        /** The slice under which these cross the Lua boundary. */
        const val SLICE = "core"
    }
}
