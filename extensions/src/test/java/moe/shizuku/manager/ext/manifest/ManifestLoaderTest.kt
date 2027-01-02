package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.cap.Capability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ManifestLoaderTest {

    @Test
    fun `parses valid manifest table`() {
        val result =
            ManifestLoader.load(
                """
                return {
                    id = "my_tool",
                    name = "My Tool",
                    version = "1.2.3",
                    description = "Example tool",
                    icon = "outlined.shield",
                    api = 6,
                    min_sdk = 30,
                    capabilities = { "power.actions", "prefs" },
                    hooks = { is_active = true, switch = true },
                }
                """
                    .trimIndent()
            )
        assertTrue("expected Ok, got $result", result is ManifestResult.Ok)
        val manifest = (result as ManifestResult.Ok).manifest
        assertEquals("my_tool", manifest.id.value)
        assertEquals("My Tool", manifest.name)
        assertEquals("1.2.3", manifest.version)
        assertEquals(setOf(Capability.POWER_ACTIONS, Capability.PREFS), manifest.capabilities)
        assertTrue(manifest.hooks.isActive)
        assertTrue(manifest.hooks.switch)
    }

    private fun withRepo(repo: String) =
        ManifestLoader.load(
            """return { id = "x", name = "Power", version = "1", api = 6, repo = $repo }"""
        )

    @Test
    fun `names the repository that its updates come from, or none`() {
        fun repoOf(repo: String) = (withRepo(repo) as ManifestResult.Ok).manifest.repo?.value
        assertEquals("kasimeka/kiri-files", repoOf("\"kasimeka/kiri-files\""))
        assertEquals(null, repoOf("nil"))
    }

    @Test
    fun `a repository that is not one on GitHub is refused`() {
        listOf("\"\"", "\"files\"", "\"a/b/c\"", "\"a/..\"", "\"https://github.com/a/b\"", "{}")
            .forEach {
                assertTrue("$it was taken", withRepo(it) is ManifestResult.Err)
            }
    }

    private fun watching(fields: String) =
        ManifestLoader.load(
            """return { id = "x", name = "Power", version = "1", api = 6, $fields }"""
        )

    private fun watched(fields: String) = (watching(fields) as ManifestResult.Ok).manifest

    @Test
    fun `one with an introduction is off until the user has read it`() {
        assertEquals(true, watched("").startsOn)
        val introduced = watched("""introduction = { "Keeps notes.", "Shows them." }""")
        assertEquals(listOf("Keeps notes.", "Shows them."), introduced.introduction)
        assertEquals(false, introduced.startsOn)
        val many = (1..9).joinToString { "\"line $it\"" }
        listOf("{ 1 }", "\"Keeps notes.\"", "{ $many }").forEach {
            assertTrue("$it was taken", watching("introduction = $it") is ManifestResult.Err)
        }
    }

    @Test
    fun `channels need the permission to notify, and names of their own`() {
        val one = """{ id = "news", name = "News", urgency = "high" }"""
        val asks = """capabilities = { "notifications" }"""
        assertEquals(listOf("news"), watched("$asks, channels = { $one }").channels.map { it.id })
        assertTrue(watching("channels = { $one }") is ManifestResult.Err)
        assertTrue(watching("$asks, channels = { $one, $one }") is ManifestResult.Err)
        assertTrue(watching("""$asks, channels = { { id = "news" } }""") is ManifestResult.Err)
    }

    @Test
    fun `watched apps and their permission need each other`() {
        val asks = """capabilities = { "foreground" }"""
        val both = """$asks, watch_apps = { "com.bank", "com.shop" }"""
        assertEquals(
            setOf("com.bank", "com.shop"),
            watched(both).watchedApps.map { it.value }.toSet(),
        )
        val many = (1..65).joinToString { "\"app$it\"" }
        listOf(
                asks,
                "$asks, watch_apps = {}",
                "$asks, watch_apps = { \"not a name\" }",
                "$asks, watch_apps = { $many }",
                "watch_apps = { \"com.bank\" }",
            )
            .forEach { assertTrue(it, watching(it) is ManifestResult.Err) }
    }

    @Test
    fun `an update that watches one more app has to be agreed to again`() {
        fun of(apps: String) =
            watched("""capabilities = { "foreground" }, watch_apps = { $apps }""")
        val one = of("\"com.bank\"")
        val two = of("\"com.bank\", \"com.shop\"")
        val plain = watched("capabilities = {}")
        assertTrue(two.asksForMoreThan(one))
        assertTrue(one.asksForMoreThan(plain))
        assertFalse(one.asksForMoreThan(two))
        assertFalse(one.asksForMoreThan(one))
    }

    @Test
    fun `the server's events and their permission need each other`() {
        val asks = """capabilities = { "server.events" }"""
        assertEquals(
            setOf(ServerEvent.STARTED, ServerEvent.CRASHED),
            watched("""$asks, hooks = { on_server_changed = { "started", "crashed" } }""")
                .hooks
                .onServerChanged,
        )
        listOf(
                asks,
                """hooks = { on_server_changed = { "started" } }""",
                "$asks, hooks = { on_server_changed = {} }",
                "$asks, hooks = { on_server_changed = true }",
                """$asks, hooks = { on_server_changed = { "started", "gone" } }""",
            )
            .forEach { assertTrue(it, watching(it) is ManifestResult.Err) }
    }

    @Test
    fun `the hook that is gone names the one to use`() {
        val refused = watching("hooks = { on_server_start = true }") as ManifestResult.Err
        assertTrue(refused.reason, "on_server_changed" in refused.reason)
    }

    private fun usingSettings(list: String) =
        """capabilities = { "settings" }, settings = { $list }"""

    @Test
    fun `settings and their permission need each other, and each says what is done with it`() {
        val manifest =
            watched(
                usingSettings(
                    """["system/screen_brightness"] = "read", ["global/zen_mode"] = "change""""
                )
            )
        assertEquals(
            mapOf(
                "global/zen_mode" to ListedUse.CHANGE,
                "system/screen_brightness" to ListedUse.READ,
            ),
            manifest.settings.mapKeys { it.key.toString() },
        )
        val many = (1..65).joinToString { """["system/s$it"] = "read"""" }
        listOf(
                """capabilities = { "settings" }""",
                """settings = { ["system/a"] = "read" }""",
                usingSettings(""),
                usingSettings(many),
                usingSettings("""["system/a"] = "write""""),
                usingSettings("""["config/a"] = "read""""),
                usingSettings("""["system/a b"] = "read""""),
                usingSettings("""["a"] = "read""""),
                usingSettings(""""system/a""""),
            )
            .forEach { assertTrue(it, watching(it) is ManifestResult.Err) }
    }

    @Test
    fun `a setting that guards the phone can be read and not changed`() {
        listOf(
                "global/adb_enabled",
                "secure/adb_enabled",
                "global/hidden_api_blacklist_exemptions",
                "secure/enabled_accessibility_services",
                "secure/default_input_method",
            )
            .forEach { name ->
                val read = watching(usingSettings("""["$name"] = "read""""))
                assertTrue(name, read is ManifestResult.Ok)
                val change = watching(usingSettings("""["$name"] = "change""""))
                assertTrue(name, change is ManifestResult.Err)
            }
    }

    @Test
    fun `accessibility services are known by the whole name of their class`() {
        val asks = """capabilities = { "accessibility" }"""
        val listed =
            watched(
                """$asks, accessibility = { ["com.a/.Taps"] = "change", ["com.b/org.c.D"] = "read" }"""
            )
        assertEquals(
            listOf("com.a/com.a.Taps", "com.b/org.c.D"),
            listed.accessibilityServices.keys.map { it.toString() },
        )
        listOf(
                asks,
                """accessibility = { ["com.a/.Taps"] = "read" }""",
                """$asks, accessibility = { ["com.a"] = "read" }""",
                """$asks, accessibility = { ["com.a/.T:com.b/.D"] = "read" }""",
            )
            .forEach { assertTrue(it, watching(it) is ManifestResult.Err) }
    }

    @Test
    fun `an update that lists more, or changes what it only read, has to be agreed to again`() {
        fun settings(list: String) = watched(usingSettings(list))
        fun services(list: String) =
            watched("""capabilities = { "accessibility" }, accessibility = { $list }""")
        val ways =
            listOf(
                Triple(::settings, "system/a", "system/b"),
                Triple(::services, "com.a/.A", "com.a/.B"),
            )
        for ((of, a, b) in ways) {
            val reads = of("""["$a"] = "read"""")
            val changes = of("""["$a"] = "change"""")
            val more = of("""["$a"] = "read", ["$b"] = "read"""")
            assertTrue(changes.asksForMoreThan(reads))
            assertTrue(more.asksForMoreThan(reads))
            assertFalse(reads.asksForMoreThan(changes))
            assertFalse(reads.asksForMoreThan(more))
            assertFalse(reads.asksForMoreThan(reads))
        }
    }

    private fun translated(translations: String) =
        ManifestLoader.load(
            """return { id = "x", name = "Power", description = "Reboot", version = "1", api = 6, translations = $translations }"""
        )

    @Test
    fun `is named in the closest language it is translated to, and its own counts as English`() {
        val source =
            """{ ["zh-Hans"] = { name = "电源", description = "重启" }, de = { description = "Neustart" } }"""
        val manifest = (translated(source) as ManifestResult.Ok).manifest
        fun namedIn(vararg languages: String) =
            manifest.inFirstOf(languages.asList()).let { it.name to it.description }
        assertEquals("电源" to "重启", namedIn("zh-Hans-CN", "zh-CN", "zh-Hans", "zh"))
        assertEquals("Power" to "Neustart", namedIn("de-DE", "de", "zh-Hans"))
        assertEquals("Power" to "Reboot", namedIn("en-US", "en", "zh-Hans"))
        assertEquals("Power" to "Reboot", namedIn("fr"))
    }

    @Test
    fun `a translation that cannot be shown is refused`() {
        listOf(
                "\"no\"",
                """{ ["Chinese!"] = { name = "x" } }""",
                """{ de = { name = "" } }""",
                """{ de = { name = "kirizuku" } }""",
            )
            .forEach { assertTrue(it, translated(it) is ManifestResult.Err) }
    }

    @Test
    fun `extracts manifest from single-file extension`() {
        val result =
            ManifestLoader.load(
                """
                return {
                    manifest = {
                        id = "single_file",
                        name = "Single File",
                        version = "0.1.0",
                        api = 6,
                    },
                    init = function() return {} end,
                }
                """
                    .trimIndent()
            )
        assertTrue("expected Ok, got $result", result is ManifestResult.Ok)
        assertEquals("single_file", (result as ManifestResult.Ok).manifest.id.value)
    }

    @Test
    fun `rejects invalid id api capability and traversal`() {
        assertTrue(
            ManifestLoader.load("""return { id = "../bad", name = "X", version = "1", api = 6 }""")
                is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load("""return { id = "ok", name = "X", version = "1", api = 99 }""")
                is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load(
                """return { id = "ok", name = "X", version = "1", api = 6, capabilities = { "nope" } }"""
            ) is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load(
                """return { id = "ok", name = "X", version = "1", api = 6, entry = "../evil.lua" }"""
            ) is ManifestResult.Err
        )
    }

    @Test
    fun `an extension of another api is refused with both versions`() {
        for (api in listOf(1, 2, 3, 4, 5, 7)) {
            val result =
                ManifestLoader.load(
                    """return { id = "ok", name = "X", version = "1", api = $api }"""
                )
            assertEquals(
                ManifestResult.Err("manifest.api is $api, and this app runs extensions of api 6"),
                result,
            )
        }
    }

    @Test
    fun `manifest VM blocks host calls`() {
        val result =
            ManifestLoader.load(
                """
                kiri._host_call("power.actions", "reboot", {})
                return { id = "ok", name = "X", version = "1", api = 6 }
                """
                    .trimIndent()
            )
        assertTrue("expected Err, got $result", result is ManifestResult.Err)
        assertTrue((result as ManifestResult.Err).reason.contains("disabled"))
    }
}
