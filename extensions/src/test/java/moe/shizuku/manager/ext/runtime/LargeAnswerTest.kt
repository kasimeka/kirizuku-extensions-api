package moe.shizuku.manager.ext.runtime

import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.vm.LuaTlv
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Test

/** Answers of the app that are more than Lua can be sent, to a task on an open screen. */
class LargeAnswerTest {

    private val tooLarge = LuaValue.Str("x".repeat(LuaTlv.BYTES_MAX + 1))

    private val registry =
        CapabilityRegistry(
            { _, _, _ -> tooLarge },
            listOf(apiNamespace("display") { on("set_size") { tooLarge } }),
        )

    private val manifest =
        ExtensionManifest(
            id = ExtensionId.parse("large_answer")!!,
            name = "Large answer",
            version = "1.0.0",
            description = "",
            icon = "outlined.widgets",
            minSdk = 24,
            entry = "init.lua",
            capabilities = setOf(Capability.DISPLAY),
            hooks = ExtensionHooks(),
        )

    /** Each click makes [call], whose result is what the title says after the click's name. */
    private fun check(call: String, title: String) {
        val entry =
            """
            return {
              init = function() return { got = "nothing" } end,
              update = function(state, event)
                kiri.spawn(function() kiri.commit({ got = event.id .. " " .. $call }) end)
                return state
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = state.got }) })
              end,
            }
            """
                .trimIndent()
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        ExtensionSession(manifest, prelude, entry, { null }, registry).use { session ->
            session.start()
            for (click in listOf("first", "second")) {
                session.dispatchClick(click)
                runBlocking {
                    withTimeout(5_000) {
                        val _ =
                            session.state.first {
                                (it as? UiScreenState.Ready)?.screen?.topBar?.title ==
                                    "$click $title"
                            }
                    }
                }
            }
        }
    }

    @Test
    fun `one of the app's own functions raises in the task, and the extension goes on`() {
        check("(pcall(kiri.read_uri, 'x') and 'answered' or 'refused')", "refused")
    }

    @Test
    fun `a public function says so like any other error`() {
        check("kiri.display.set_size({}).error.code", "too_large")
    }
}
