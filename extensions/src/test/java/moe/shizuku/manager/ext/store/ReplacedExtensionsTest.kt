package moe.shizuku.manager.ext.store

import java.io.File
import moe.shizuku.manager.ext.FakeSharedPreferences
import moe.shizuku.manager.ext.manifest.ExtensionId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplacedExtensionsTest {
    @get:Rule val folder = TemporaryFolder()

    private val prefs = FakeSharedPreferences()
    private val old = listOf("firewall", "rotation").map(::id)
    private val new = id("app-manager")

    private fun id(name: String) = requireNotNull(ExtensionId.parse(name))

    private fun store() = ExtensionStore(folder.root, prefs, noAssets())

    @Test
    fun `nothing moves when nothing is left of the old ones`() {
        assertFalse(store().replace(old, new))
        assertFalse(store().hasChoice(new))
    }

    @Test
    fun `the new one is on when any of the old ones was`() {
        store().setEnabled(old[0], false)

        assertTrue(store().replace(old, new))

        assertTrue(store().isEnabled(new))
        assertFalse(store().hasChoice(old[0]))
    }

    @Test
    fun `the new one is off and out of the list when all of the old ones were`() {
        old.forEach {
            store().setEnabled(it, false)
            store().setHidden(it, true)
        }

        assertTrue(store().replace(old, new))

        assertEquals(false to true, store().isEnabled(new) to store().isHidden(new))
    }

    @Test
    fun `what the user chose for the new one stays`() {
        store().setEnabled(new, false)
        store().setEnabled(old[0], true)

        assertTrue(store().replace(old, new))

        assertFalse(store().isEnabled(new))
    }

    @Test
    fun `a downloaded copy of an old one is deleted`() {
        val copy = File(folder.root, "extensions/firewall").apply { mkdirs() }

        assertTrue(store().replace(old, new))

        assertFalse(copy.exists())
    }
}
