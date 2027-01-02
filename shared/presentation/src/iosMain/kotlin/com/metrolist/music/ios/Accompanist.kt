package com.metrolist.music.ios

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** Below this, a step back of the lyrics clock is taken as jitter and held, as on Android. */
private const val CLOCK_HOLD_LIMIT_MS = 1000L

/** Android's AccompanistLyrics.heldPosition: small backward steps keep [previous] unless the step is a [jump]. */
fun heldPosition(previous: Long, candidate: Long, jump: Boolean): Long {
    val next = candidate.coerceIn(0L, Int.MAX_VALUE.toLong())
    return if (!jump && next < previous && previous - next < CLOCK_HOLD_LIMIT_MS) previous else next
}

/**
 * Accompanist's breathing dots over a break of [durationMs], three dots with its default phases:
 * 3 s in, breathing, a 3 s dip and rise, 0.2 s still and 0.2 s out, all shortened together when the
 * break is shorter than their sum. Every function takes the time since the break began, in ms.
 */
class BreathingDots(durationMs: Double) {
    private val valid = durationMs > 0
    private val duration = durationMs.coerceAtLeast(1.0)
    private val factor = (duration / (ENTER + DIP + STILL + EXIT)).coerceAtMost(1.0)
    private val enterEnd = ENTER * factor
    private val exitStart = duration - EXIT * factor
    private val stillStart = exitStart - STILL * factor
    private val dipStart = stillStart - DIP * factor
    private val breathing = (dipStart - enterEnd).coerceAtLeast(0.0)
    private val hasBreathing = breathing > 16
    private val halfCycles = (breathing / 1500).roundToInt().coerceAtLeast(1).let { if (it % 2 == 0) it + 1 else it }
    private val period = 2 * breathing / halfCycles
    private val dotSpan = (exitStart - enterEnd).coerceAtLeast(1.0) / COUNT

    fun scale(time: Double): Double =
        when {
            !valid -> 0.0
            time < enterEnd -> smooth(time / enterEnd) * if (hasBreathing) 0.8 else 1.0
            hasBreathing && time < dipStart -> 0.9 - 0.1 * cos((time - enterEnd) / period * 2 * PI)
            time < dipStart -> 1.0
            time < stillStart ->
                0.8 + 0.2 * cos(((time - dipStart) / (stillStart - dipStart).coerceAtLeast(1e-6)).coerceIn(0.0, 1.0) * 2 * PI)
            time < exitStart -> 1.0
            else -> smooth((duration - time) / (duration - exitStart).coerceAtLeast(1e-6))
        }

    fun alpha(time: Double): Double =
        when {
            !valid -> 0.0
            time < enterEnd -> smooth(time / enterEnd)
            time < exitStart -> 1.0
            else -> smooth((duration - time) / (duration - exitStart).coerceAtLeast(1e-6))
        }

    /** The dots light up one after another over the break. */
    fun dotAlpha(index: Int, time: Double): Double = 0.2 + 0.8 * ((time - enterEnd - dotSpan * index) / dotSpan).coerceIn(0.0, 1.0)

    /** The share of its height the dots' row takes: it opens and closes in 220 ms. */
    fun visibility(time: Double): Double =
        if (!valid || time < 0 || time >= duration) 0.0 else minOf(smooth(time / 220), smooth((duration - time) / 220))

    private fun smooth(value: Double): Double {
        val t = value.coerceIn(0.0, 1.0)
        return t * t * (3 - 2 * t)
    }

    companion object {
        const val COUNT = 3
        private const val ENTER = 3000.0
        private const val DIP = 3000.0
        private const val STILL = 200.0
        private const val EXIT = 200.0
    }
}
