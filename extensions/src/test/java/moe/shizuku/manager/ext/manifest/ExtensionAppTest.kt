package moe.shizuku.manager.ext.manifest

import moe.shizuku.manager.ext.store.ExtensionStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionAppTest {
    private val opens =
        """opens = { { label = "Notes", mime_types = { "text/*", "application/octet-stream" }, extensions = { "txt" } } }"""

    private fun source(
        app: String,
        name: String = "Notes",
        api: Int = 6,
        capabilities: String = "\"app\"",
    ) =
        """return { id = "notes", name = "$name", version = "1", icon = "outlined.edit", api = $api,
          capabilities = { $capabilities }, app = $app }"""

    private fun load(source: String): ExtensionManifest =
        when (val result = ManifestLoader.load(source)) {
            is ManifestResult.Ok -> result.manifest
            is ManifestResult.Err -> error(result.reason)
        }

    private fun checkRefused(source: String, reason: String) {
        val result = ManifestLoader.load(source)
        assertTrue("$result", result is ManifestResult.Err && reason in result.reason)
    }

    @Test
    fun `an app has the manifest's icon and a place among the apps unless it says otherwise`() {
        val app = load(source("""{ name = "My notes", $opens }""")).app
        assertEquals(
            ExtensionApp(
                name = "kiri My notes",
                icon = "outlined.edit",
                launcher = true,
                opens =
                    listOf(
                        FileHandler(
                            label = "kiri Notes",
                            actions = setOf(OpenAction.VIEW),
                            mimeTypes = setOf("text/*", "application/octet-stream"),
                            extensions = setOf("txt"),
                        )
                    ),
            ),
            app,
        )
    }

    @Test
    fun `a disabled extension's app is the same from the cache`() {
        val source = source("""{ name = "My notes", launcher = false, $opens }""")
        val manifest = load(source)
        assertEquals(
            manifest,
            ExtensionStore.cachedManifest(ExtensionStore.encodeManifest(manifest, source), source),
        )
    }

    @Test
    fun `no name is the host's own, however it is written`() {
        listOf(
                "kirizuku",
                "kirizuku",
                " KIRI-zuku ",
                "k i r i z u k u",
                "Kirizukú",
                "Ｋｉｒｉｚｕｋｕ",
                "Shizuku",
            )
            .forEach { name ->
                checkRefused(source("nil", name = name), "the name of the app itself")
                checkRefused(source("""{ name = "$name" }"""), "the name of the app itself")
                checkRefused(
                    source(
                        """{ name = "x", opens = { { label = "$name", mime_types = { "a/b" } } } }"""
                    ),
                    "the name of the app itself",
                )
            }
    }

    @Test
    fun `the prefix does not complete the host's name`() {
        listOf("zuku", "Zuku", "z-u k u").forEach { name ->
            checkRefused(source("""{ name = "$name" }"""), "the name of the app itself")
        }
    }

    @Test
    fun `a name that has the host's in it is fine`() {
        assertEquals("kirizuku Files", load(source("nil", name = "kirizuku Files")).name)
    }

    @Test
    fun `an app that cannot be is refused with the reason`() {
        checkRefused(source("""{ name = "x" }""", capabilities = ""), "needs the capability 'app'")
        checkRefused(source("""{ name = "x", launcher = false }"""), "needs 'launcher' or 'opens'")
        checkRefused(source("""{ name = "${"x".repeat(31)}" }"""), "1..30 characters")
        checkRefused(source("""{ name = "x", opens = { { label = "x" } } }"""), "at least one type")
        checkRefused(
            source("""{ name = "x", opens = { { label = "x", mime_types = { "text" } } } }"""),
            "not a type",
        )
        checkRefused(
            source(
                """{ name = "x", opens = { { label = "x", mime_types = { "a/b" }, extensions = { ".txt" } } } }"""
            ),
            "without its dot",
        )
        checkRefused(
            source(
                """{ name = "x", opens = { { label = "x", mime_types = { "a/b" }, actions = { "edit" } } } }"""
            ),
            "'edit' is not one of",
        )
    }

    private val packages =
        FileHandler(
            label = "Packages",
            actions = setOf(OpenAction.VIEW),
            mimeTypes =
                setOf("application/vnd.android.package-archive", "application/octet-stream"),
            extensions = setOf("apk"),
        )

    @Test
    fun `a type of its own is enough and one for any file needs the ending`() {
        assertTrue(
            packages.accepts(OpenAction.VIEW, "application/vnd.android.package-archive", "download")
        )
        assertTrue(packages.accepts(OpenAction.VIEW, "application/octet-stream", "a.b.APK"))
        assertTrue(packages.accepts(OpenAction.VIEW, null, "a.apk"))
        assertFalse(packages.accepts(OpenAction.VIEW, "application/octet-stream", "apk"))
        assertFalse(packages.accepts(OpenAction.VIEW, "application/octet-stream", null))
        assertFalse(packages.accepts(OpenAction.VIEW, "text/plain", "a.apk"))
        assertFalse(
            packages.accepts(OpenAction.SHARE, "application/vnd.android.package-archive", "a.apk")
        )
    }

    @Test
    fun `any file is any file without endings and a family has its types`() {
        assertTrue(
            packages
                .copy(mimeTypes = setOf("*/*"), extensions = emptySet())
                .accepts(OpenAction.VIEW, "a/b", null)
        )
        assertTrue(
            packages.copy(mimeTypes = setOf("image/*")).accepts(OpenAction.VIEW, "image/png", null)
        )
        assertFalse(
            packages
                .copy(mimeTypes = setOf("image/*"))
                .accepts(OpenAction.VIEW, "imagery/png", null)
        )
    }
}
