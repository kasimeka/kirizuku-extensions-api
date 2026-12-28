package moe.shizuku.manager.ext.runtime

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val SPACING_MIN = 100.milliseconds
private val SPACING_MAX = 1.seconds

/** Leaves at least nine tenths of the time free, however large the screen or slow the phone. */
private const val REST_SHARE = 10

/** Between two answers to one that follows, whose screen took [rebuild] to take in the last. */
internal fun answerSpacing(rebuild: Duration): Duration =
    (rebuild * REST_SHARE).coerceIn(SPACING_MIN, SPACING_MAX)
