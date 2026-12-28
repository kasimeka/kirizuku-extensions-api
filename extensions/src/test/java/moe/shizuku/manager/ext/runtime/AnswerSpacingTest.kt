package moe.shizuku.manager.ext.runtime

import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerSpacingTest {
    @Test
    fun `a small screen is answered ten times a second`() {
        assertEquals(100.milliseconds, answerSpacing(0.milliseconds))
        assertEquals(100.milliseconds, answerSpacing(4.milliseconds))
    }

    @Test
    fun `a large one less often, by how long it takes to rebuild`() {
        assertEquals(460.milliseconds, answerSpacing(46.milliseconds))
    }

    @Test
    fun `no screen waits longer than a second`() {
        assertEquals(1.seconds, answerSpacing(5.seconds))
    }
}
