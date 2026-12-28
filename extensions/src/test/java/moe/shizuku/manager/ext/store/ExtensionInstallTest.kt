package moe.shizuku.manager.ext.store

import java.io.File
import moe.shizuku.manager.ext.FakeSharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExtensionInstallTest {
    @get:Rule val folder = TemporaryFolder()

    private val prefs = FakeSharedPreferences()
    private val installed by lazy { File(folder.root, "extensions/demo") }
    private val locked by lazy { File(installed, "lib") }

    private fun store() = ExtensionStore(folder.root, prefs, noAssets())

    private fun install(version: String): InstallResult =
        store()
            .installPackage(
                """
                return {
                  id = "demo",
                  name = "Demo",
                  version = "$version",
                  description = "",
                  icon = "outlined.widgets",
                  api = 6,
                  min_sdk = 24,
                  capabilities = {},
                }
                """
                    .trimIndent()
                    .encodeToByteArray(),
                "demo.lua",
            )

    private fun versions() = store().listUser().map { it.manifest.version }

    @After
    fun unlock() {
        folder.root.walkTopDown().filter(File::isDirectory).forEach {
            val _ = it.setWritable(true)
        }
    }

    @Test
    fun `an update does not wait for the old version to be deleted`() {
        assertTrue(install("1.0.0") is InstallResult.Ok)
        assertTrue(locked.mkdirs())
        File(locked, "kept.lua").writeText("")
        assertTrue(locked.setWritable(false))

        val result = install("2.0.0")

        assertTrue("$result", result is InstallResult.Ok)
        assertEquals(listOf("2.0.0"), versions())
    }

    @Test
    fun `an update that was cut short leaves the version from before it`() {
        assertTrue(install("1.0.0") is InstallResult.Ok)
        assertTrue(installed.renameTo(File(installed.parentFile, ".old-demo")))

        assertEquals(listOf("1.0.0"), versions())
        assertTrue(File(installed, "init.lua").isFile)
    }

    @Test
    fun `an update leaves nothing of the old version`() {
        assertTrue(install("1.0.0") is InstallResult.Ok)
        File(installed, "gone.lua").writeText("")

        assertTrue(install("2.0.0") is InstallResult.Ok)

        assertEquals(listOf("demo"), installed.parentFile?.list()?.toList())
        assertEquals(setOf("init.lua", "manifest.lua"), installed.list()?.toSet())
    }
}
