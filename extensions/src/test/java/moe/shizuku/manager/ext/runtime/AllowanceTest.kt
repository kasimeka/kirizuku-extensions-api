package moe.shizuku.manager.ext.runtime

import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test

class AllowanceTest {
    private fun allowance() = Allowance(unitsMax = 1.0, unitsPerSecond = 0.1)

    @Test
    fun `a burst is let through and pays for itself afterwards`() {
        val allowance = allowance()
        assertEquals(Duration.ZERO, allowance.wait(0.seconds))
        allowance.take(0.seconds, 1.5)
        assertEquals(5.seconds, allowance.wait(0.seconds))
        assertEquals(3.seconds, allowance.wait(2.seconds))
        assertEquals(Duration.ZERO, allowance.wait(6.seconds))
    }

    @Test
    fun `rest is not saved up beyond one burst`() {
        val allowance = allowance()
        allowance.take(1.hours, 2.0)
        assertEquals(10.seconds, allowance.wait(1.hours))
    }
}
