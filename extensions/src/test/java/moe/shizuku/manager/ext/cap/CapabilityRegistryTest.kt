package moe.shizuku.manager.ext.cap

import moe.shizuku.manager.ext.api.ApiErrorCode
import moe.shizuku.manager.ext.api.ApiResult
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.refuse
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class CapabilityRegistryTest {

    private val id = ExtensionId.parse("test_ext")!!

    private fun context(vararg granted: Capability) = CallContext(id, granted.toSet())

    private val public =
        CapabilityRegistry(
            { _, method, _ -> "core:$method".lua() },
            listOf(
                apiNamespace("power") {
                    on("screen_off") { "off".lua() }
                    on("shutdown") { refuse(ApiErrorCode.UNAVAILABLE, "not running") }
                }
            ),
        )

    @Test
    fun `the functions directly on kiri need no capability`() {
        assertEquals("core:ping".lua(), public.invokeCore(context(), "ping", LuaValue.Nil))
    }

    @Test
    fun `a public function answers an extension that declared its capability`() {
        val declared = context(Capability.POWER_ACTIONS)
        assertEquals(
            ApiResult.ok("off".lua()),
            public.invokeApi(declared, "power.screen_off", LuaValue.Nil),
        )
        assertEquals(
            ApiResult.error(ApiErrorCode.UNAVAILABLE, "not running"),
            public.invokeApi(declared, "power.shutdown", LuaValue.Nil),
        )
    }

    @Test
    fun `a public function is refused without its capability and when there is none of that name`() {
        fun checkRefused(ctx: CallContext, path: String) {
            assertThrows(SecurityException::class.java) {
                public.invokeApi(ctx, path, LuaValue.Nil)
            }
        }
        checkRefused(context(Capability.FILES_READ), "power.screen_off")
        checkRefused(context(Capability.POWER_ACTIONS), "power.explode")
    }

    @Test
    fun `a host cannot answer a function that is not in the contract`() {
        assertThrows(IllegalArgumentException::class.java) {
            CapabilityRegistry(
                { _, _, _ -> LuaValue.Nil },
                listOf(apiNamespace("power") { on("explode") { LuaValue.Nil } }),
            )
        }
    }
}
