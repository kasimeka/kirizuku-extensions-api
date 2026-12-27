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
                    api = 5,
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
            """return { id = "x", name = "Power", version = "1", api = 5, repo = $repo }"""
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
            """return { id = "x", name = "Power", version = "1", api = 5, $fields }"""
        )

    private fun watched(fields: String) = (watching(fields) as ManifestResult.Ok).manifest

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

    private fun translated(translations: String) =
        ManifestLoader.load(
            """return { id = "x", name = "Power", description = "Reboot", version = "1", api = 5, translations = $translations }"""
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
                        api = 5,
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
            ManifestLoader.load("""return { id = "../bad", name = "X", version = "1", api = 5 }""")
                is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load("""return { id = "ok", name = "X", version = "1", api = 99 }""")
                is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load(
                """return { id = "ok", name = "X", version = "1", api = 5, capabilities = { "nope" } }"""
            ) is ManifestResult.Err
        )
        assertTrue(
            ManifestLoader.load(
                """return { id = "ok", name = "X", version = "1", api = 5, entry = "../evil.lua" }"""
            ) is ManifestResult.Err
        )
    }

    @Test
    fun `an extension of another api is refused with both versions`() {
        for (api in listOf(1, 2, 3, 4, 6)) {
            val result =
                ManifestLoader.load(
                    """return { id = "ok", name = "X", version = "1", api = $api }"""
                )
            assertEquals(
                ManifestResult.Err("manifest.api is $api, and this app runs extensions of api 5"),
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
                return { id = "ok", name = "X", version = "1", api = 5 }
                """
                    .trimIndent()
            )
        assertTrue("expected Err, got $result", result is ManifestResult.Err)
        assertTrue((result as ManifestResult.Err).reason.contains("disabled"))
    }
}
