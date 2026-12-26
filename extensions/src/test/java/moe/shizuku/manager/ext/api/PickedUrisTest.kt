package moe.shizuku.manager.ext.api

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PickedUrisTest {
    @Test
    fun `only what was picked is known`() {
        val picked = PickedUris().apply { add(listOf("content://docs/1")) }
        assertTrue("content://docs/1" in picked)
        assertFalse("content://docs/2" in picked)
    }

    @Test
    fun `the oldest pick makes room, unless it was picked again`() {
        val picked =
            PickedUris().apply { add((0 until PickedUris.PICKED_MAX).map { "content://docs/$it" }) }
        picked.add(listOf("content://docs/0"))
        picked.add(listOf("content://docs/new"))
        assertTrue("content://docs/0" in picked)
        assertFalse("content://docs/1" in picked)
        assertTrue("content://docs/new" in picked)
    }
}
