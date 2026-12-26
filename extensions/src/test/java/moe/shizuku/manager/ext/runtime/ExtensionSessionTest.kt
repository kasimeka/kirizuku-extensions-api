package moe.shizuku.manager.ext.runtime

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.cap.CapabilityRegistry
import moe.shizuku.manager.ext.cap.CoreFunctions
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.ui.UiNode
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionSessionTest {

    private fun prelude(): String = File("src/main/assets/extensions/_prelude.lua").readText()

    private val noCore = CoreFunctions { _, _, _ -> LuaValue.Nil }

    private fun prefsRegistry(get: () -> LuaValue): CapabilityRegistry =
        CapabilityRegistry(noCore, listOf(apiNamespace("prefs") { on("get") { get() } }))

    private fun manifest(caps: Set<Capability> = setOf(Capability.PREFS)): ExtensionManifest =
        ExtensionManifest(
            id = ExtensionId.parse("session_test")!!,
            name = "Session Test",
            version = "1.0.0",
            description = "",
            icon = "outlined.widgets",
            minSdk = 24,
            entry = "init.lua",
            capabilities = caps,
            hooks = ExtensionHooks(),
        )

    @Test
    fun `mounts view dispatches click and resumes async coroutine job`() {
        val registry = prefsRegistry { LuaValue.Bool(true) }
        val entry =
            """
            local ui = kiri.ui
            return {
              init = function()
                return { text = "initial" }
              end,
              update = function(state, event)
                if event.type == "click" and event.id == "load" then
                  state.text = "loading"
                  kiri.spawn(function()
                    local v = kiri.value(kiri.prefs.get({ key = "k" }))
                    local s = kiri.state()
                    s.text = v and "loaded-async" or "false"
                    kiri.commit(s)
                  end)
                end
                return state
              end,
              view = function(state)
                return ui.screen({
                  top_bar = ui.top_bar({ title = "Demo" }),
                  body = ui.text({ text = state.text }),
                })
              end,
            }
            """
                .trimIndent()

        val initialReady = CountDownLatch(1)
        val asyncReady = CountDownLatch(1)
        var latestText = ""
        val observerScope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest(), prelude(), entry, { null }, registry).use { session ->
                observerScope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Ready) {
                            val txt = (st.screen.body as? UiNode.TextBlock)?.text.orEmpty()
                            latestText = txt
                            if (txt == "initial") initialReady.countDown()
                            if (txt == "loaded-async") asyncReady.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("initial view timed out", initialReady.await(5, TimeUnit.SECONDS))
                session.dispatchClick("load")
                assertTrue(
                    "async coroutine view timed out (last=$latestText)",
                    asyncReady.await(5, TimeUnit.SECONDS),
                )
                assertEquals("loaded-async", latestText)
            }
        } finally {
            observerScope.cancel()
        }
    }

    @Test
    fun `isolates capability denial as Failed state`() {
        val registry = CapabilityRegistry(noCore)
        val entry =
            """
            return {
              init = function()
                kiri.shell.run({ command = "id" })
                return {}
              end,
              view = function() return kiri.ui.screen({}) end,
            }
            """
                .trimIndent()
        val failed = CountDownLatch(1)
        var msg = ""
        val observerScope = CoroutineScope(Dispatchers.Default)
        try {
            ExtensionSession(manifest(emptySet()), prelude(), entry, { null }, registry).use {
                session ->
                observerScope.launch {
                    session.state.collect { st ->
                        if (st is UiScreenState.Failed) {
                            msg = st.message
                            failed.countDown()
                        }
                    }
                }
                session.start()
                assertTrue("expected Failed state", failed.await(5, TimeUnit.SECONDS))
                assertTrue("expected capability message, got: $msg", msg.contains("needs 'shell'"))
            }
        } finally {
            observerScope.cancel()
        }
    }

    /** Runs [entry] and [steps], then waits until [done] holds for the session. */
    private fun runSession(
        entry: String,
        registry: CapabilityRegistry = CapabilityRegistry(noCore),
        steps: (ExtensionSession) -> Unit,
        done: (UiScreenState, UiNavRequest?) -> Boolean,
    ) {
        ExtensionSession(manifest(), prelude(), entry.trimIndent(), { null }, registry).use {
            session ->
            session.start()
            steps(session)
            runBlocking {
                withTimeout(5_000) {
                    combine(session.state, session.navRequest, ::Pair).first {
                        done(it.first, it.second)
                    }
                }
            }
        }
    }

    private fun title(state: UiScreenState): String? =
        (state as? UiScreenState.Ready)?.screen?.topBar?.title

    private val folders =
        """
        return {
          init = function() return { depth = 0 } end,
          update = function(state, event)
            if event.id == "open" then state.depth = state.depth + 1 end
            if event.id == "up" then state.depth = state.depth - 1 end
            return state
          end,
          view = function(state)
            return kiri.ui.screen({
              top_bar = kiri.ui.top_bar({
                title = "depth " .. state.depth,
                back_id = state.depth > 0 and "up" or nil,
              }),
            })
          end,
        }
        """

    @Test
    fun `back pressed right after a tap closes what the tap opened`() {
        runSession(
            folders,
            steps = { session ->
                session.dispatchClick("open")
                session.dispatchClick("open")
                session.dispatchBack()
            },
        ) { state, nav ->
            assertEquals("the extension was left", null, nav)
            title(state) == "depth 1"
        }
    }

    @Test
    fun `back leaves the extension from its first screen and from a failed one`() {
        runSession(folders, steps = { it.dispatchBack() }) { _, nav -> nav == UiNavRequest.Leave }
        runSession(
            "return { init = function() error('broken') end }",
            steps = { it.dispatchBack() },
        ) { state, nav ->
            state is UiScreenState.Failed && nav == UiNavRequest.Leave
        }
    }

    @Test
    fun `a refused host call ends its coroutine and not the extension`() {
        val entry =
            """
            return {
              init = function() return { taps = 0 } end,
              update = function(state, event)
                if event.id == "ask" then
                  kiri.spawn(function() kiri.sleep_ms(1) end)
                else
                  kiri.spawn(function()
                    pcall(kiri.sleep_ms, 1)
                    state.taps = state.taps + 1
                    kiri.commit(state)
                  end)
                end
                return state
              end,
              view = function(state)
                return kiri.ui.screen({ top_bar = kiri.ui.top_bar({ title = "taps " .. state.taps }) })
              end,
            }
            """
        runSession(
            entry,
            CapabilityRegistry({ _, _, _ -> throw SecurityException("permission denied") }),
            steps = { session ->
                session.dispatchClick("ask")
                session.dispatchClick("tap")
            },
        ) { state, _ ->
            assertTrue("the extension failed: $state", state !is UiScreenState.Failed)
            title(state) == "taps 1"
        }
    }

    @Test
    fun `an extension can navigate straight from update`() {
        val entry =
            """
            return {
              init = function() return {} end,
              update = function(state)
                kiri.open_app_detail("com.example", 10)
                return state
              end,
              view = function() return kiri.ui.screen({}) end,
            }
            """
        runSession(entry, steps = { it.dispatchClick("app") }) { state, nav ->
            assertTrue("the extension failed: $state", state !is UiScreenState.Failed)
            nav == UiNavRequest.OpenAppDetail("com.example", 10)
        }
    }
}
