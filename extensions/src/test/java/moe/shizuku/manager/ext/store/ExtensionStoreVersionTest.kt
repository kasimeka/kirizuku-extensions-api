package moe.shizuku.manager.ext.store

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtensionStoreVersionTest {
    @Test
    fun `isNewerVersion compares semantic version segments`() {
        assertTrue(ExtensionStore.isNewerVersion("1.1.7", "1.1.6"))
        assertTrue(ExtensionStore.isNewerVersion("1.2.0", "1.1.9"))
        assertTrue(ExtensionStore.isNewerVersion("2.0", "1.9.9"))
        assertTrue(ExtensionStore.isNewerVersion("v1.2.1", "1.2.0"))
        assertFalse(ExtensionStore.isNewerVersion("1.1.6", "1.1.6"))
        assertFalse(ExtensionStore.isNewerVersion("1.1.5", "1.1.6"))
        assertFalse(ExtensionStore.isNewerVersion("1.0.9", "1.1.0"))
        assertFalse(ExtensionStore.isNewerVersion("", "1.0.0"))
    }

    @Test
    fun `an extension that got its own repository is updated from there`() {
        assertEquals(
            "kasimeka/kirizuku-files",
            ExtensionStore.currentRepo("files", "kasimeka/kirizuku-extensions"),
        )
        assertEquals(
            "kasimeka/kirizuku-extensions",
            ExtensionStore.currentRepo("shell", "kasimeka/kirizuku-extensions"),
        )
        assertEquals("alice/extensions", ExtensionStore.currentRepo("files", "alice/extensions"))
    }
}
