package moe.shizuku.manager.ext.store

import java.io.File
import moe.shizuku.manager.ext.api.PackageName
import moe.shizuku.manager.ext.cap.Capability
import moe.shizuku.manager.ext.manifest.AccessibilityServiceId
import moe.shizuku.manager.ext.manifest.AndroidSetting
import moe.shizuku.manager.ext.manifest.ExtensionHooks
import moe.shizuku.manager.ext.manifest.ExtensionId
import moe.shizuku.manager.ext.manifest.ExtensionManifest
import moe.shizuku.manager.ext.manifest.ListedUse
import moe.shizuku.manager.ext.manifest.ManifestText
import moe.shizuku.manager.ext.manifest.ServerEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NewestExtensionTest {
    private fun manifest(version: String) =
        ExtensionManifest(
            id = requireNotNull(ExtensionId.parse("files")),
            name = "Files",
            version = version,
            description = "Files on the phone",
            icon = ExtensionManifest.DEFAULT_ICON,
            minSdk = 24,
            entry = ExtensionManifest.DEFAULT_ENTRY,
            capabilities = setOf(Capability.FILES_READ),
            hooks = ExtensionHooks(),
        )

    private fun builtIn(version: String, enabled: Boolean = true) =
        InstalledExtension(manifest(version), ExtensionSource.BuiltIn("extensions/files"), enabled)

    private fun downloaded(version: String, enabled: Boolean = true) =
        InstalledExtension(manifest(version), ExtensionSource.User(File("files")), enabled)

    private fun checkWins(
        expected: InstalledExtension,
        builtIn: InstalledExtension,
        downloaded: InstalledExtension,
    ) = assertEquals(listOf(expected), ExtensionStore.newestOf(listOf(builtIn), listOf(downloaded)))

    @Test
    fun `an app update with a newer copy takes over from the downloaded one`() {
        checkWins(builtIn("2.1.0"), builtIn("2.1.0"), downloaded("2.0.4"))
    }

    @Test
    fun `a newer download takes over from the copy in the app`() {
        checkWins(downloaded("2.1.1"), builtIn("2.1.0"), downloaded("2.1.1"))
    }

    @Test
    fun `of the same version the copy in the app is used`() {
        checkWins(builtIn("2.1.0"), builtIn("2.1.0"), downloaded("2.1.0"))
    }

    @Test
    fun `the newest is also the one shown while the extension is off`() {
        checkWins(
            builtIn("2.1.0", enabled = false),
            builtIn("2.1.0", enabled = false),
            downloaded("2.0.4", enabled = false),
        )
    }

    @Test
    fun `what is remembered of a manifest holds only for that manifest`() {
        val remembered = ExtensionStore.encodeManifest(manifest("2.0.4"), "version 2.0.4")

        assertEquals(manifest("2.0.4"), ExtensionStore.cachedManifest(remembered, "version 2.0.4"))
        val translated =
            manifest("2.0.4").copy(translations = mapOf("zh-Hans" to ManifestText("文件", "浏览")))
        assertEquals(
            translated,
            ExtensionStore.cachedManifest(ExtensionStore.encodeManifest(translated, "x"), "x"),
        )
        val watching =
            manifest("2.0.4").copy(watchedApps = setOfNotNull(PackageName.parse("com.bank")))
        assertEquals(
            watching,
            ExtensionStore.cachedManifest(ExtensionStore.encodeManifest(watching, "x"), "x"),
        )
        val listing =
            manifest("2.0.4")
                .copy(
                    hooks =
                        ExtensionHooks(
                            onServerChanged = setOf(ServerEvent.CRASHED),
                            onSettingChanged = true,
                        ),
                    settings =
                        mapOf(checkNotNull(AndroidSetting.parse("system/a")) to ListedUse.CHANGE),
                    accessibilityServices =
                        mapOf(
                            checkNotNull(AccessibilityServiceId.parse("a.b/.C")) to ListedUse.READ
                        ),
                )
        assertEquals(
            listing,
            ExtensionStore.cachedManifest(ExtensionStore.encodeManifest(listing, "x"), "x"),
        )
        assertNull(ExtensionStore.cachedManifest(remembered, "version 2.1.0"))
        assertNull(
            ExtensionStore.cachedManifest(
                remembered.replace("\"api\":6", "\"api\":5"),
                "version 2.0.4",
            )
        )
    }

    @Test
    fun `code from HEAD is used over the same version in the app, until the app has a newer one`() {
        fun head(version: String) =
            downloaded(version).copy(track = ExtensionTrack.Head("c0ffee", "beef"))
        checkWins(head("2.1.0"), builtIn("2.1.0"), head("2.1.0"))
        checkWins(builtIn("2.2.0"), builtIn("2.2.0"), head("2.1.0"))
    }
}
