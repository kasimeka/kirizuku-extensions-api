package moe.shizuku.manager.ext.runtime

import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ext.api.ApiNamespace
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.ExtensionGrant
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The public API through the real Lua VM, prelude, session and registry, with a namespace of two
 * functions.
 */
class PublicApiSessionTest {
    private val asked = CopyOnWriteArrayList<Capability>()
    private val called = CopyOnWriteArrayList<String>()

    private val files: ApiNamespace =
        apiNamespace("files") {
            on("read_text") {
                called += "read_text"
                pickedUri("path").lua()
            }
            on("status") {
                called += "status"
                LuaValue.Nil
            }
            on("mkdir") {
                called += "mkdir"
                LuaValue.Nil
            }
        }

    private fun manifest(capabilities: Set<Capability>) =
        ExtensionManifest(
            id = requireNotNull(ExtensionId.parse("public_api")),
            name = "Public API",
            version = "1.0.0",
            description = "",
            icon = ExtensionManifest.DEFAULT_ICON,
            minSdk = 24,
            entry = ExtensionManifest.DEFAULT_ENTRY,
            capabilities = capabilities,
            hooks = ExtensionHooks(),
        )

    /** What [body] returned, shown by an extension that ran it in a coroutine of its own. */
    private fun run(
        body: String,
        capabilities: Set<Capability> = setOf(Capability.FILES_READ, Capability.FILES_WRITE),
        grant: ExtensionGrant = ExtensionGrant.Once,
    ): String {
        val entry =
            """
            local function body()
              $body
            end
            return {
              init = function()
                kiri.spawn(function()
                  local ok, answer = pcall(body)
                  kiri.commit({ answer = tostring(answer) })
                end)
                return { answer = "" }
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "t" }), body = kiri.ui.text({ text = state.answer }) })
              end,
            }
            """
                .trimIndent()
        val session =
            ExtensionSession(
                manifest = manifest(capabilities),
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(files)),
                pickerHandler = { listOf("content://picked") },
                permissionHandler = {
                    asked += it.capability
                    grant
                },
            )
        return session.use {
            it.start()
            runBlocking {
                    withTimeout(ANSWER_MS_MAX) {
                        it.state.first { state -> answerIn(state).isNotEmpty() }
                    }
                }
                .let(::answerIn)
        }
    }

    private fun answerIn(state: UiScreenState): String =
        when (state) {
            is UiScreenState.Ready -> (state.screen.body as UiNode.TextBlock).text
            is UiScreenState.Failed -> error(state.message)
            UiScreenState.Loading -> ""
        }

    @Test
    fun `a function that needs only the declaration does not ask`() {
        assertEquals("true", run("""return kiri.files.status().ok"""))
        assertEquals(listOf("status"), called)
        assertEquals(emptyList<Capability>(), asked)
    }

    @Test
    fun `reading a file asks the user first`() {
        val body = """return kiri.files.read_text({ path = "/a" }).error.code"""
        assertEquals("denied", run(body, grant = ExtensionGrant.Denied))
        assertEquals(listOf(Capability.FILES_READ), asked)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a document that nobody picked stays closed`() {
        assertEquals(
            "denied",
            run("""return kiri.files.read_text({ path = "content://other" }).error.code"""),
        )
        assertEquals(listOf("read_text"), called)
    }

    @Test
    fun `a document is open to the extension the user picked it for`() {
        assertEquals(
            "content://picked",
            run("""return kiri.files.read_text({ path = kiri.pick_open_document() }).value"""),
        )
    }

    @Test
    fun `a function that prompts runs once the user agrees`() {
        assertEquals("true", run("""return kiri.files.mkdir({ path = "/a" }).ok"""))
        assertEquals(listOf(Capability.FILES_WRITE), asked)
        assertEquals(listOf("mkdir"), called)
    }

    @Test
    fun `what the user refuses is an answer and never reaches the host`() {
        assertEquals(
            "denied",
            run(
                """return kiri.files.mkdir({ path = "/a" }).error.code""",
                grant = ExtensionGrant.Denied,
            ),
        )
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a capability that is not declared is an error without a prompt`() {
        val answer =
            run(
                """return kiri.files.mkdir({ path = "/a" })""",
                capabilities = setOf(Capability.FILES_READ),
            )
        assertTrue(answer, "needs 'files.write'" in answer)
        assertEquals(emptyList<Capability>(), asked)
        assertEquals(emptyList<String>(), called)
    }

    @Test
    fun `a hook that runs without a screen cannot use what is not declared`() {
        val entry =
            """
            return {
              switch_is_on = function()
                local ok, answer = pcall(kiri.files.mkdir, { path = "/a" })
                return tostring(answer)
              end,
            }
            """
                .trimIndent()
        val answer =
            ExtensionHeadlessRunner(
                    preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                    capabilities = CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(files)),
                )
                .callHook(manifest(setOf(Capability.FILES_READ)), entry, "switch_is_on")
        assertTrue(answer.toString(), "needs 'files.write'" in answer.toString())
        assertEquals(emptyList<String>(), called)
    }

    private companion object {
        const val ANSWER_MS_MAX = 10_000L
    }
}
