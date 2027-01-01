package moe.shizuku.manager.ext.cap

import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import moe.shizuku.manager.ext.FakeSharedPreferences
import moe.shizuku.manager.ext.api.apiNamespace
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ManifestLoader
import moe.shizuku.manager.ext.manifest.ManifestResult
import moe.shizuku.manager.ext.manifest.ServerEvent
import moe.shizuku.manager.ext.runtime.ExtensionHeadlessRunner
import moe.shizuku.manager.ext.runtime.ExtensionSession
import moe.shizuku.manager.ext.runtime.UiPermissionRequest
import moe.shizuku.manager.ext.runtime.UiScreenState
import moe.shizuku.manager.ext.vm.LuaResult
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Hermetic tests for runtime extension permissions and Shizuku-style grant lifetimes. */
class ExtensionPermissionsTest {

    @Test
    fun `permanent timed once denied and revoke respect fake clock`() {
        var now = 1_000L
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { now }
        val ext = requireNotNull(ExtensionId.parse("demo"))

        assertTrue(perms.check(ext, Capability.APPS_READ))
        assertFalse(perms.check(ext, Capability.WIFI))

        perms.record(ext, Capability.WIFI, ExtensionGrant.Once)
        assertFalse(perms.check(ext, Capability.WIFI))

        perms.record(ext, Capability.WIFI, ExtensionGrant.Timed(now + 5_000L))
        assertTrue(perms.check(ext, Capability.WIFI))
        assertEquals(1, perms.listGrants(ext).size)

        now += 6_000L
        assertFalse(perms.check(ext, Capability.WIFI))
        assertEquals(0, perms.listGrants(ext).size)

        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Permanent)
        assertTrue(perms.check(ext, Capability.FIREWALL))
        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Denied)
        assertFalse(perms.check(ext, Capability.FIREWALL))

        perms.record(ext, Capability.FIREWALL, ExtensionGrant.Permanent)
        perms.record(ext, Capability.DISPLAY, ExtensionGrant.Permanent)
        assertEquals(2, perms.listGrants(ext).size)
        perms.revoke(ext, Capability.DISPLAY)
        assertEquals(1, perms.listGrants(ext).size)
        perms.revokeAll(ext)
        assertEquals(0, perms.listGrants(ext).size)
    }

    @Test
    fun `every answer is told, whoever gave it`() {
        val permissions = ExtensionPermissions(FakeSharedPreferences()) { 1_000L }
        val extension = requireNotNull(ExtensionId.parse("demo"))
        var told = 0
        permissions.onChange { told += 1 }

        permissions.record(extension, Capability.WIFI, ExtensionGrant.Permanent)
        val afterAllowing = told
        permissions.revoke(extension, Capability.WIFI)

        assertTrue(afterAllowing > 0)
        assertTrue(told > afterAllowing)
    }

    @Test
    fun `session prompts on sensitive await and caches permanent grant`() {
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { 10_000L }
        val prompts = mutableListOf<UiPermissionRequest>()
        val executed = mutableListOf<String>()
        val execLatch = AtomicReference(CountDownLatch(1))
        val promptLatch = AtomicReference(CountDownLatch(1))
        val registry = displayRegistry { name ->
            executed.add(name)
            execLatch.get().countDown()
        }
        val manifest =
            (ManifestLoader.load(
                    """
                    return {
                      id = "permtest",
                      name = "Perm Test",
                      version = "1.0.0",
                      api = 6,
                      capabilities = { "display" },
                    }
                    """
                        .trimIndent()
                ) as ManifestResult.Ok)
                .manifest
        val entry =
            """
            return {
              init = function()
                return { done = 0 }
              end,
              update = function(state, event)
                if event.type == "click" then
                  kiri.spawn(function()
                    kiri.display[event.id]({})
                    local s = kiri.state()
                    s.done = s.done + 1
                    kiri.commit(s)
                  end)
                end
                return state
              end,
              view = function(state)
                return kiri.ui.screen({ body = kiri.ui.note({ text = tostring(state.done) }) })
              end,
            }
            """
                .trimIndent()
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        val nextDecision = AtomicReference<ExtensionGrant>(ExtensionGrant.Denied)
        val ready = CountDownLatch(1)
        val scope = CoroutineScope(Dispatchers.Default)

        try {
            ExtensionSession(
                    manifest = manifest,
                    preludeSource = prelude,
                    entrySource = entry,
                    moduleLoader = { null },
                    capabilities = registry,
                    permissions = perms,
                    permissionHandler = { req ->
                        prompts.add(req)
                        val decision = nextDecision.get()
                        promptLatch.get().countDown()
                        decision
                    },
                )
                .use { session ->
                    scope.launch {
                        session.state.collect { if (it is UiScreenState.Ready) ready.countDown() }
                    }
                    session.start()
                    assertTrue(ready.await(3, TimeUnit.SECONDS))

                    execLatch.set(CountDownLatch(1))
                    session.dispatchClick("status")
                    assertTrue("status did not execute", execLatch.get().await(3, TimeUnit.SECONDS))
                    assertEquals(listOf("status"), executed)
                    assertEquals(0, prompts.size)

                    nextDecision.set(ExtensionGrant.Denied)
                    promptLatch.set(CountDownLatch(1))
                    session.dispatchClick("set_density")
                    assertTrue(
                        "expected prompt for set_density",
                        promptLatch.get().await(3, TimeUnit.SECONDS),
                    )
                    assertEquals(1, prompts.size)
                    assertEquals(listOf("status"), executed)

                    nextDecision.set(ExtensionGrant.Once)
                    execLatch.set(CountDownLatch(1))
                    session.dispatchClick("set_density")
                    assertTrue(
                        "set_density did not execute after Once grant",
                        execLatch.get().await(3, TimeUnit.SECONDS),
                    )
                    assertEquals(2, prompts.size)
                    assertEquals(listOf("status", "set_density"), executed)

                    nextDecision.set(ExtensionGrant.Permanent)
                    execLatch.set(CountDownLatch(1))
                    session.dispatchClick("set_size")
                    assertTrue(
                        "set_size did not execute after Permanent grant",
                        execLatch.get().await(3, TimeUnit.SECONDS),
                    )
                    assertEquals(3, prompts.size)
                    assertEquals(listOf("status", "set_density", "set_size"), executed)

                    execLatch.set(CountDownLatch(1))
                    session.dispatchClick("set_size")
                    assertTrue(
                        "set_size did not execute on cached grant",
                        execLatch.get().await(3, TimeUnit.SECONDS),
                    )
                    assertEquals("permanent grant should not prompt again", 3, prompts.size)
                    assertEquals(listOf("status", "set_density", "set_size", "set_size"), executed)
                }
        } finally {
            scope.cancel()
        }
    }

    private fun displayRegistry(ran: (String) -> Unit): CapabilityRegistry {
        val display =
            apiNamespace("display") {
                for (name in listOf("status", "set_size", "set_density")) {
                    on(name) {
                        ran(name)
                        LuaValue.Nil
                    }
                }
            }
        return CapabilityRegistry({ _, _, _ -> LuaValue.Nil }, listOf(display))
    }

    /**
     * Two calls that need the same grant, made at once. Returns what ran and how often the user was
     * asked.
     */
    private fun callTwiceAtOnce(grant: ExtensionGrant): Pair<Set<String>, Int> {
        val executed = Collections.synchronizedSet(mutableSetOf<String>())
        val both = CountDownLatch(2)
        val registry = displayRegistry { name ->
            executed.add(name)
            both.countDown()
        }
        val manifest =
            (ManifestLoader.load(
                    """return { id = "atonce", name = "At once", version = "1.0.0", api = 6, capabilities = { "display" } }"""
                ) as ManifestResult.Ok)
                .manifest
        val entry =
            """
            return {
              init = function()
                kiri.spawn(function() kiri.display.set_size({}) end)
                kiri.spawn(function() kiri.display.set_density({}) end)
                return {}
              end,
              view = function() return kiri.ui.screen({ body = kiri.ui.note({ text = "" }) }) end,
            }
            """
                .trimIndent()
        var askedCount = 0
        ExtensionSession(
                manifest = manifest,
                preludeSource = File("src/main/assets/extensions/_prelude.lua").readText(),
                entrySource = entry,
                moduleLoader = { null },
                capabilities = registry,
                permissions = ExtensionPermissions(FakeSharedPreferences()) { 1_000L },
            )
            .use { session ->
                session.start()
                runBlocking {
                    withTimeoutOrNull(PROMPTS_MS_MAX) {
                        while (executed.size < 2) {
                            val request =
                                session.permissionRequest.first { it != null || executed.size == 2 }
                            if (request == null) break
                            askedCount += 1
                            session.completePermission(request, grant)
                            yield()
                        }
                    }
                }
                both.await(1, TimeUnit.SECONDS)
            }
        return executed.toSet() to askedCount
    }

    @Test
    fun `a lasting grant answers every call that was waiting for it`() {
        assertEquals(
            setOf("set_size", "set_density") to 1,
            callTwiceAtOnce(ExtensionGrant.Permanent),
        )
    }

    @Test
    fun `calls made at once are asked about one after the other when each is allowed once`() {
        assertEquals(setOf("set_size", "set_density") to 2, callTwiceAtOnce(ExtensionGrant.Once))
    }

    private val bootMod =
        (ManifestLoader.load(
                    """
                    return {
                      id = "boot_mod",
                      name = "Boot Mod",
                      version = "1.0.0",
                      api = 6,
                      has_ui = false,
                      capabilities = { "display", "server.events" },
                      hooks = { on_server_changed = { "started" } },
                    }
                    """
                        .trimIndent()
                ) as ManifestResult.Ok)
                .manifest

    private val bootEntry =
        """
        return {
          on_server_changed = function(info)
            kiri.display.set_density({ density = info.uid })
          end,
        }
        """
            .trimIndent()

    @Test
    fun `a hook that was allowed over ADB does nothing on a root server that comes meanwhile`() {
        val levels = ArrayDeque(listOf(PermissionLevel.ADB))
        val perms =
            ExtensionPermissions(
                FakeSharedPreferences(),
                { levels.removeFirstOrNull() ?: PermissionLevel.ROOT },
            ) {
                1_000
            }
        perms.record(
            bootMod.id,
            Capability.DISPLAY,
            ExtensionGrant.Permanent,
            PermissionLevel.ADB,
        )
        val calls = mutableListOf<String>()
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        val runner =
            ExtensionHeadlessRunner(prelude, displayRegistry { name -> calls.add(name) }, perms)
        val payload = LuaValue.map("uid" to LuaValue.of(0))
        val result = runner.callHook(bootMod, bootEntry, "on_server_changed", payload)
        assertTrue("a refusal is an answer: $result", result is LuaResult.Ok)
        assertEquals(emptyList<String>(), calls)
    }

    @Test
    fun `on_server_changed enforces runtime grants in headless runner`() {
        val prefs = FakeSharedPreferences()
        val perms = ExtensionPermissions(prefs) { 1_000L }
        val calls = mutableListOf<String>()
        val registry = displayRegistry { name -> calls.add(name) }
        val manifest = bootMod
        val entry = bootEntry
        assertFalse(manifest.hasUi)
        assertEquals(setOf(ServerEvent.STARTED), manifest.hooks.onServerChanged)
        val prelude = File("src/main/assets/extensions/_prelude.lua").readText()
        val runner = ExtensionHeadlessRunner(prelude, registry, perms)
        val payload = LuaValue.map("uid" to LuaValue.of(2000), "sdk" to LuaValue.of(36))

        val denied = runner.callHook(manifest, entry, "on_server_changed", payload)
        assertTrue("a refusal is an answer: $denied", denied is LuaResult.Ok)
        assertTrue(calls.isEmpty())

        perms.record(manifest.id, Capability.DISPLAY, ExtensionGrant.Permanent)
        val allowed = runner.callHook(manifest, entry, "on_server_changed", payload)
        assertTrue("expected success after grant: $allowed", allowed is LuaResult.Ok)
        assertEquals(listOf("set_density"), calls)
    }

    @Test
    fun `being allowed ADB is not being allowed root`() {
        var level = PermissionLevel.ADB
        val permissions = ExtensionPermissions(FakeSharedPreferences(), { level }) { 1_000 }
        val id = requireNotNull(ExtensionId.parse("one"))
        permissions.record(id, Capability.APPOPS, ExtensionGrant.Permanent)
        permissions.record(id, Capability.FIREWALL, ExtensionGrant.Permanent, PermissionLevel.ROOT)
        permissions.record(
            id,
            Capability.DISPLAY,
            ExtensionGrant.Timed(2_000),
            PermissionLevel.ROOT,
        )
        assertEquals(setOf(Capability.APPOPS, Capability.FIREWALL), permissions.allowed(id))

        level = PermissionLevel.ROOT
        assertEquals(setOf(Capability.FIREWALL, Capability.DISPLAY), permissions.allowed(id))
    }

    @Test
    fun `refusing root leaves ADB, and taking ADB away takes root away`() {
        val permissions =
            ExtensionPermissions(FakeSharedPreferences(), { PermissionLevel.ROOT }) { 1_000 }
        val id = requireNotNull(ExtensionId.parse("one"))
        listOf(Capability.APPOPS, Capability.FIREWALL).forEach {
            permissions.record(id, it, ExtensionGrant.Permanent)
        }

        permissions.record(id, Capability.APPOPS, ExtensionGrant.Denied)
        permissions.revoke(id, Capability.FIREWALL, PermissionLevel.ADB)

        assertEquals(emptyMap<Capability, ExtensionGrant>(), permissions.listGrants(id))
        assertEquals(
            mapOf(Capability.APPOPS to ExtensionGrant.Permanent),
            permissions.listGrants(id, PermissionLevel.ADB),
        )
    }

    private fun ExtensionPermissions.allowed(id: ExtensionId): Set<Capability> =
        listOf(Capability.APPOPS, Capability.FIREWALL, Capability.DISPLAY)
            .filter { check(id, it) }
            .toSet()

    private companion object {
        /** The first prompt comes with the VM's start. */
        const val PROMPTS_MS_MAX = 3_000L
    }

    @Test
    fun `an extension that replaces others gets what they were allowed, the longest of each`() {
        val prefs = FakeSharedPreferences()
        val permissions = ExtensionPermissions(prefs) { 1_000 }
        val (first, second, new) =
            listOf("first", "second", "new").map { requireNotNull(ExtensionId.parse(it)) }
        permissions.record(first, Capability.APPOPS, ExtensionGrant.Timed(2_000))
        permissions.record(second, Capability.APPOPS, ExtensionGrant.Permanent)
        permissions.record(second, Capability.FIREWALL, ExtensionGrant.Timed(3_000))
        permissions.record(
            second,
            Capability.FIREWALL,
            ExtensionGrant.Timed(4_000),
            PermissionLevel.ROOT,
        )

        permissions.replace(listOf(first, second), new)

        assertEquals(
            mapOf(
                Capability.APPOPS to ExtensionGrant.Permanent,
                Capability.FIREWALL to ExtensionGrant.Timed(3_000),
            ),
            permissions.listGrants(new),
        )
        assertEquals(
            mapOf(Capability.FIREWALL to ExtensionGrant.Timed(4_000)),
            permissions.listGrants(new, PermissionLevel.ROOT),
        )
        assertTrue(permissions.listGrants(first).isEmpty())
        assertTrue(permissions.listGrants(second).isEmpty())
    }
}
