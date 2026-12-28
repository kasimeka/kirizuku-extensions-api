package moe.shizuku.manager.ext.runtime

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * What an extension may use without the user having touched anything: up to [unitsMax] at once,
 * then as fast as [unitsPerSecond] comes back. Work is never refused, only made to wait, so what is
 * taken can go below nothing.
 */
class Allowance(private val unitsMax: Double, private val unitsPerSecond: Double) {
    private var units = unitsMax
    private var countedAt = Duration.ZERO

    fun take(now: Duration, taken: Double) {
        units = unitsAt(now) - taken
        countedAt = now
    }

    /** How long until there is something left to take. */
    fun wait(now: Duration): Duration {
        val left = unitsAt(now)
        return if (left > 0) Duration.ZERO else (-left / unitsPerSecond).seconds
    }

    private fun unitsAt(now: Duration): Double {
        val passed = (now - countedAt).coerceAtLeast(Duration.ZERO)
        return (units + passed / 1.seconds * unitsPerSecond).coerceAtMost(unitsMax)
    }

    companion object {
        /** Seconds of processor time: one second at once, and a tenth of the time from then on. */
        fun ofWork() = Allowance(unitsMax = 1.0, unitsPerSecond = 0.1)

        /**
         * What a hook takes of [ofWork], when it worked for so long itself and made [hostCalls].
         */
        fun hookWork(worked: Duration, hostCalls: Int): Double =
            worked / 1.seconds + HOOK_S + hostCalls * HOST_CALL_S

        /**
         * What the phone does to run a hook, and to answer a call, on other threads and in other
         * apps.
         */
        private const val HOOK_S = 0.02
        private const val HOST_CALL_S = 0.005
    }
}
