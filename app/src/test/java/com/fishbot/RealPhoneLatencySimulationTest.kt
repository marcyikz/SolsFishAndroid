package com.fishbot

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

/**
 * Real-phone closed-loop simulation: MediaProjection capture + AccessibilityService dispatch on a real
 * Android device adds ~140ms between a dispatched tap and the moment its effect shows up in the
 * captured frame that [ReelController.step] sees.
 *
 * Physics (Sol's RNG mobile fishing bar):
 *  - each discrete tap-and-release (20..38ms press, >= 8ms release gap) adds a forward step impulse;
 *  - no tap (or a sustained hold > 60ms) lets gravity pull the bar back down.
 *
 * The controller only ever sees a frame that is [LATENCY_MS] old. These tests prove it neither
 * machine-guns blind bursts that rocket the bar past the target ("taps way too fast") nor stalls
 * without tapping while the bar sinks below the target ("refuses to tap").
 */
class RealPhoneLatencySimulationTest {

    companion object {
        private const val LATENCY_MS = 140L
        private const val FRAME_MS = 33L       // ~30 FPS ImageReader capture
        private const val PHYS_DT_MS = 5L
        private const val TRACK_LEFT = 326
        private const val TRACK_RIGHT = 652
    }

    private data class Tap(val startMs: Long, val durationMs: Long, var applied: Boolean = false)

    private class BarPhysics(initialPos: Float) {
        var pos = initialPos.coerceIn(0f, 1f)
            private set
        private var vel = 0f
        private var lastReleaseMs = -1000L
        var rejectedHoldTaps = 0
            private set

        private val gravityAccel = 1.20f
        private val dampingPerSec = 2.00f
        private val tapImpulse = 0.135f

        fun step(nowMs: Long, dtMs: Long, taps: MutableList<Tap>) {
            val dtSec = dtMs / 1000f
            val it = taps.iterator()
            while (it.hasNext()) {
                val tap = it.next()
                if (!tap.applied && tap.startMs <= nowMs) {
                    tap.applied = true
                    val gap = tap.startMs - lastReleaseMs
                    if (tap.durationMs in 16L..35L && gap >= 8L) {
                        vel += tapImpulse
                    } else {
                        rejectedHoldTaps++
                    }
                    lastReleaseMs = tap.startMs + tap.durationMs
                }
                if (tap.applied && tap.startMs + tap.durationMs <= nowMs) it.remove()
            }
            vel -= gravityAccel * dtSec
            vel *= (1f - dampingPerSec * dtSec).coerceAtLeast(0f)
            pos = (pos + vel * dtSec).coerceIn(0f, 1f)
            if ((pos <= 0f && vel < 0f) || (pos >= 1f && vel > 0f)) vel = 0f
        }
    }

    private data class LatencyMetrics(
        val inTargetRatio: Float,
        val meanAbsError: Float,
        val maxOvershoot: Float,
        val maxTapsPerSecWindow: Float,
        val steadyTapsPerSec: Float,
        val longestStallBelowMs: Long,
        val maxTapCount: Int,
        val allDiscrete: Boolean,
        val alwaysActive: Boolean,
        val rejectedHoldTaps: Int,
        val totalTaps: Int
    ) {
        override fun toString(): String =
            "ratio=$inTargetRatio err=$meanAbsError overshoot=$maxOvershoot peakTps=$maxTapsPerSecWindow " +
                "steadyTps=$steadyTapsPerSec stallBelowMs=$longestStallBelowMs maxTapCount=$maxTapCount " +
                "discrete=$allDiscrete active=$alwaysActive holds=$rejectedHoldTaps taps=$totalTaps"
    }

    private fun simulate(
        durationMs: Long,
        initialPos: Float,
        halfWidth: Float,
        steadyStartMs: Long,
        latencyMs: Long = LATENCY_MS,
        baseTapPeriodMs: Long = 34L,
        target: (Long) -> Float
    ): LatencyMetrics {
        val span = (TRACK_RIGHT - TRACK_LEFT).toFloat()
        val ctrl = ReelController().apply { reset() }
        val physics = BarPhysics(initialPos)
        val taps = mutableListOf<Tap>()
        // Ring of (timeMs, playerPos, targetCenter) samples so the controller sees a stale frame
        val history = ArrayDeque<Triple<Long, Float, Float>>()
        val tapTimes = mutableListOf<Long>()

        var gestureBusyUntil = 0L
        var nextFrameMs = 0L
        var ticks = 0
        var inTarget = 0
        var errSum = 0f
        var maxOvershoot = 0f
        var maxTapCount = 0
        var allDiscrete = true
        var alwaysActive = true
        var stallStart = -1L
        var longestStall = 0L
        var lastTapMs = -1L

        var now = 0L
        while (now <= durationMs) {
            if (now > 0L) physics.step(now, PHYS_DT_MS, taps)
            val tc = target(now).coerceIn(0.05f, 0.95f)
            history.addLast(Triple(now, physics.pos, tc))
            while (history.size > 1 && history[1].first <= now - latencyMs) history.removeFirst()

            if (now >= nextFrameMs) {
                nextFrameMs += FRAME_MS
                val (_, seenPos, seenTarget) = history.first()
                val px = (TRACK_LEFT + seenPos * span).toInt()
                val tl = (TRACK_LEFT + (seenTarget - halfWidth).coerceIn(0f, 1f) * span).toInt()
                val tr = (TRACK_LEFT + (seenTarget + halfWidth).coerceIn(0f, 1f) * span).toInt().coerceAtLeast(tl + 10)
                val scan = MinigameScan(px, tl, tr, TRACK_LEFT, TRACK_RIGHT, targetOccludedLeft = px >= tl - 4)
                val d = ctrl.step(scan, now, baseTapPeriodMs, false)
                if (!d.activeInMinigame) alwaysActive = false
                if (d.shouldTap) {
                    if (d.tapDurationMs !in 16L..34L || d.tapCount !in 1..3 ||
                        d.tapPeriodMs < d.tapDurationMs + 10L || d.nextPauseMs < d.tapDurationMs + 8L
                    ) {
                        allDiscrete = false
                    }
                    maxTapCount = maxOf(maxTapCount, d.tapCount)
                    if (now >= gestureBusyUntil) {
                        ctrl.markTapDispatched(now, d)
                        // Real phones: the gesture itself reaches Roblox some ms later; the observation lag
                        // models the full round trip, so taps start immediately in physics.
                        for (k in 0 until d.tapCount) {
                            taps.add(Tap(now + k * d.tapPeriodMs, d.tapDurationMs))
                            tapTimes.add(now + k * d.tapPeriodMs)
                        }
                        gestureBusyUntil = now + (d.tapCount - 1) * d.tapPeriodMs + d.tapDurationMs
                        lastTapMs = now
                    }
                } else if (d.errorNorm < 0f) {
                    // Mirror ProjectionService calling BotAccessibilityService.cancelPendingTaps() on overshoot release
                    taps.removeAll { !it.applied && it.startMs > now }
                    gestureBusyUntil = minOf(gestureBusyUntil, now)
                }
            }

            if (now >= steadyStartMs) {
                ticks++
                val err = physics.pos - tc
                errSum += abs(err)
                if (abs(err) <= halfWidth) inTarget++
                maxOvershoot = maxOf(maxOvershoot, err - halfWidth)
                // Stall: bar clearly below the target block and nothing tapped for a long time
                if (err < -halfWidth) {
                    val sinceTap = if (lastTapMs < 0) now else now - lastTapMs
                    if (stallStart < 0) stallStart = now
                    longestStall = maxOf(longestStall, minOf(now - stallStart, sinceTap))
                } else {
                    stallStart = -1L
                }
            }
            now += PHYS_DT_MS
        }

        // Peak tap rate in any 500ms window
        var peak = 0
        var j = 0
        for (i in tapTimes.indices) {
            while (tapTimes[i] - tapTimes[j] >= 500L) j++
            peak = maxOf(peak, i - j + 1)
        }
        val steadyTaps = tapTimes.count { it >= steadyStartMs }
        val steadySec = ((durationMs - steadyStartMs).coerceAtLeast(1L)) / 1000f

        return LatencyMetrics(
            inTargetRatio = if (ticks > 0) inTarget.toFloat() / ticks else 0f,
            meanAbsError = if (ticks > 0) errSum / ticks else 1f,
            maxOvershoot = maxOvershoot,
            maxTapsPerSecWindow = peak / 0.5f,
            steadyTapsPerSec = steadyTaps / steadySec,
            longestStallBelowMs = longestStall,
            maxTapCount = maxTapCount,
            allDiscrete = allDiscrete,
            alwaysActive = alwaysActive,
            rejectedHoldTaps = physics.rejectedHoldTaps,
            totalTaps = tapTimes.size
        )
    }

    private fun assertHealthy(name: String, m: LatencyMetrics, minRatio: Float, maxErr: Float, maxOvershoot: Float) {
        assertTrue("$name: decisions must be discrete 1..3 taps of 16..34ms ($m)", m.allDiscrete)
        assertTrue("$name: must stay active in minigame ($m)", m.alwaysActive)
        assertTrue("$name: no tap may be rejected as a hold ($m)", m.rejectedHoldTaps == 0)
        assertTrue("$name: never queue 4+ taps in one decision ($m)", m.maxTapCount <= 3)
        assertTrue("$name: in-target ratio >= $minRatio ($m)", m.inTargetRatio >= minRatio)
        assertTrue("$name: mean error <= $maxErr ($m)", m.meanAbsError <= maxErr)
        assertTrue("$name: overshoot past target edge <= $maxOvershoot (\"taps too fast\") ($m)", m.maxOvershoot <= maxOvershoot)
        assertTrue("$name: peak tap rate must stay bounded <= 36 taps/s ($m)", m.maxTapsPerSecWindow <= 36f)
        assertTrue("$name: must not stall below target > 450ms (\"refuses to tap\") ($m)", m.longestStallBelowMs <= 450L)
    }

    @Test
    fun latency140ms_stationaryTarget_locksWithoutOvershootOrStall() {
        for (tc in listOf(0.35f, 0.62f, 0.80f)) {
            val m = simulate(durationMs = 6000L, initialPos = 0.0f, halfWidth = 0.08f, steadyStartMs = 2000L) { tc }
            assertHealthy("stationary@$tc", m, minRatio = 0.75f, maxErr = 0.065f, maxOvershoot = 0.06f)
            assertTrue("stationary@$tc must keep tapping to hover against gravity ($m)", m.steadyTapsPerSec >= 2f)
        }
    }

    @Test
    fun latency140ms_coldStartFarBelow_climbsWithoutRocketingPastTarget() {
        // Classic overshoot scenario: bar at 0, target high. With 140ms blind lag an uncompensated
        // controller fires 6+ taps before the screen updates and slams the bar into the top wall.
        val m = simulate(durationMs = 4000L, initialPos = 0.0f, halfWidth = 0.07f, steadyStartMs = 0L) { 0.55f }
        assertTrue("cold start must never hit the top wall ($m)", m.maxOvershoot <= 0.10f)
        assertTrue("cold start must not stall ($m)", m.longestStallBelowMs <= 1500L)
        assertTrue("cold start must stay discrete ($m)", m.allDiscrete && m.maxTapCount <= 3)
    }

    @Test
    fun latency140ms_risingTarget_tracks() {
        val m = simulate(durationMs = 5000L, initialPos = 0.25f, halfWidth = 0.085f, steadyStartMs = 800L) { t ->
            0.25f + 0.60f * (t / 5000f)
        }
        assertHealthy("rising", m, minRatio = 0.70f, maxErr = 0.075f, maxOvershoot = 0.07f)
    }

    @Test
    fun latency140ms_fallingTarget_tracksAndReleases() {
        val m = simulate(durationMs = 5000L, initialPos = 0.82f, halfWidth = 0.085f, steadyStartMs = 800L) { t ->
            0.82f - 0.62f * (t / 5000f)
        }
        assertHealthy("falling", m, minRatio = 0.70f, maxErr = 0.075f, maxOvershoot = 0.07f)
    }

    @Test
    fun latency140ms_fastReversingTarget_tracks() {
        // Medium-fast reversing fish (6.0s period, max speed 0.26/s): stays tightly locked under 140ms lag
        val med = simulate(durationMs = 8000L, initialPos = 0.525f, halfWidth = 0.095f, steadyStartMs = 800L) { t ->
            (0.525 + 0.25 * sin(2.0 * PI * (t / 1000.0) / 6.0)).toFloat()
        }
        assertHealthy("reversing-6s", med, minRatio = 0.65f, maxErr = 0.085f, maxOvershoot = 0.07f)

        // Extreme fast-reversing sweep (4.2s period, max speed 0.486/s vs 0.60/s gravity limit):
        // causal 140ms lag adds ~0.07-0.12 phase lag, so verify no wild overshoot and no stall.
        val fast = simulate(durationMs = 8000L, initialPos = 0.525f, halfWidth = 0.095f, steadyStartMs = 800L) { t ->
            (0.525 + 0.325 * sin(2.0 * PI * (t / 1000.0) / 4.2)).toFloat()
        }
        assertHealthy("reversing-4.2s", fast, minRatio = 0.30f, maxErr = 0.14f, maxOvershoot = 0.11f)
    }

    @Test
    fun latency140ms_cadenceAdaptsToTargetMotion() {
        val stationary = simulate(durationMs = 6000L, initialPos = 0.0f, halfWidth = 0.08f, steadyStartMs = 2000L) { 0.62f }
        val rising = simulate(durationMs = 5000L, initialPos = 0.25f, halfWidth = 0.085f, steadyStartMs = 800L) { t ->
            0.25f + 0.60f * (t / 5000f)
        }
        val falling = simulate(durationMs = 5000L, initialPos = 0.82f, halfWidth = 0.085f, steadyStartMs = 800L) { t ->
            0.82f - 0.62f * (t / 5000f)
        }
        assertTrue(
            "rising tap rate (${rising.steadyTapsPerSec}) must exceed falling (${falling.steadyTapsPerSec})",
            rising.steadyTapsPerSec > falling.steadyTapsPerSec
        )
        assertTrue(
            "stationary hover (${stationary.steadyTapsPerSec}) must exceed falling (${falling.steadyTapsPerSec})",
            stationary.steadyTapsPerSec > falling.steadyTapsPerSec
        )
    }

    @Test
    fun latencySweep_80to180ms_staysStable() {
        for (lat in listOf(80L, 120L, 160L, 180L)) {
            val m = simulate(durationMs = 6000L, initialPos = 0.0f, halfWidth = 0.08f, steadyStartMs = 2000L, latencyMs = lat) { 0.60f }
            assertHealthy("stationary latency=${lat}ms", m, minRatio = 0.65f, maxErr = 0.075f, maxOvershoot = 0.08f)
        }
    }

    /**
     * High-gravity Sol's RNG catch-up test (from live phone video: P:14% -> T:79%):
     * Strong downward gravity (~0.55/sec) with ~0.04/tap step climb under 120-140ms round-trip lag.
     * Proves ReelController climbs rapidly from 0.14 into [0.715..0.865] within <= 2.0s without
     * getting stuck below 0.30 and without wild overshoot past the target.
     */
    @Test
    fun latency140ms_highGravity_14to79CatchUp_climbsRapidlyWithoutStallingOrWildOvershoot() {
        val span = (TRACK_RIGHT - TRACK_LEFT).toFloat()
        val targetCenter = 0.79f
        val halfWidth = 0.075f
        val gravityPerSec = 0.55f
        val stepPerTap = 0.040f

        for (latencyMs in listOf(120L, 140L)) {
            val ctrl = ReelController().apply { reset() }
            var pos = 0.14f
            var lastReleaseMs = -1000L
            var rejectedHolds = 0
            var allDiscrete = true
            var alwaysActive = true
            val taps = mutableListOf<Tap>()
            val history = ArrayDeque<Pair<Long, Float>>()

            var gestureBusyUntil = 0L
            var nextFrameMs = 0L
            var reachedTargetAtMs = -1L
            var maxPos = pos
            var maxOvershoot = 0f
            var postReachTicks = 0
            var postReachInTarget = 0
            var totalTaps = 0

            var now = 0L
            while (now <= 5000L) {
                if (now > 0L) {
                    val dtSec = PHYS_DT_MS / 1000f
                    val it = taps.iterator()
                    while (it.hasNext()) {
                        val tap = it.next()
                        if (!tap.applied && tap.startMs <= now) {
                            tap.applied = true
                            val gap = tap.startMs - lastReleaseMs
                            if (tap.durationMs in 16L..35L && gap >= 8L) {
                                pos = (pos + stepPerTap).coerceIn(0f, 1f)
                            } else {
                                rejectedHolds++
                            }
                            lastReleaseMs = tap.startMs + tap.durationMs
                        }
                        if (tap.applied && tap.startMs + tap.durationMs <= now) it.remove()
                    }
                    pos = (pos - gravityPerSec * dtSec).coerceIn(0f, 1f)
                }

                history.addLast(now to pos)
                while (history.size > 1 && history[1].first <= now - latencyMs) history.removeFirst()

                if (now >= nextFrameMs) {
                    nextFrameMs += FRAME_MS
                    val seenPos = history.first().second
                    val px = (TRACK_LEFT + seenPos * span).toInt()
                    val tl = (TRACK_LEFT + (targetCenter - halfWidth) * span).toInt()
                    val tr = (TRACK_LEFT + (targetCenter + halfWidth) * span).toInt()
                    val scan = MinigameScan(px, tl, tr, TRACK_LEFT, TRACK_RIGHT, targetOccludedLeft = px >= tl - 4)
                    val d = ctrl.step(scan, now, 30L, false)
                    if (!d.activeInMinigame) alwaysActive = false
                    if (d.shouldTap) {
                        if (d.tapDurationMs !in 16L..26L || d.tapCount !in 1..3 || d.tapPeriodMs < d.tapDurationMs + 10L) {
                            allDiscrete = false
                        }
                        if (now >= gestureBusyUntil) {
                            ctrl.markTapDispatched(now, d)
                            for (k in 0 until d.tapCount) {
                                taps.add(Tap(now + k * d.tapPeriodMs, d.tapDurationMs))
                            }
                            gestureBusyUntil = now + (d.tapCount - 1) * d.tapPeriodMs + d.tapDurationMs
                            totalTaps += d.tapCount
                        }
                    } else if (d.errorNorm < 0f) {
                        // Mirrors ProjectionService calling cancelPendingTaps() on overshoot release
                        taps.removeAll { !it.applied && it.startMs > now }
                        gestureBusyUntil = minOf(gestureBusyUntil, now)
                    }
                }

                maxPos = maxOf(maxPos, pos)
                maxOvershoot = maxOf(maxOvershoot, pos - (targetCenter + halfWidth))
                if (reachedTargetAtMs < 0L && pos >= targetCenter - halfWidth) {
                    reachedTargetAtMs = now
                }
                if (now >= 2000L) {
                    postReachTicks++
                    if (abs(pos - targetCenter) <= halfWidth + 0.02f) postReachInTarget++
                }
                now += PHYS_DT_MS
            }

            val steadyRatio = if (postReachTicks > 0) postReachInTarget.toFloat() / postReachTicks else 0f
            val info = "lat=${latencyMs}ms reachedAt=${reachedTargetAtMs}ms maxPos=$maxPos overshoot=$maxOvershoot " +
                "steadyRatio=$steadyRatio taps=$totalTaps holds=$rejectedHolds"
            assertTrue("High-gravity catch-up must stay discrete ($info)", allDiscrete)
            assertTrue("High-gravity catch-up must stay active ($info)", alwaysActive)
            assertTrue("High-gravity catch-up must have 0 rejected holds ($info)", rejectedHolds == 0)
            assertTrue("Must not stall below 0.30 — expected reach target >= 0.715 within <= 2000ms ($info)", reachedTargetAtMs in 1L..2000L)
            assertTrue("Must not overshoot wildly past target ($info)", maxOvershoot <= 0.13f)
            assertTrue("Must hold near target after catch-up ($info)", steadyRatio >= 0.65f)
        }
    }

    /**
     * Fast-darting target with >= 0.85/sec darts and sudden reversals under 140ms observation lag.
     * Proves ReelController chases rapid darts promptly without stalling or wild overshoot.
     */
    @Test
    fun latency140ms_fastDartingTarget_tracksSuddenDartsAndReversals() {
        val m = simulate(
            durationMs = 6000L,
            initialPos = 0.30f,
            halfWidth = 0.09f,
            steadyStartMs = 400L,
            latencyMs = LATENCY_MS,
            baseTapPeriodMs = 30L
        ) { nowMs ->
            val t = nowMs / 1000f
            when {
                t < 0.6f -> 0.30f
                t < 1.2f -> 0.30f + 0.90f * (t - 0.6f)   // +0.90/s upward dart -> 0.84
                t < 2.2f -> 0.84f
                t < 3.3f -> 0.84f - 0.52f * (t - 2.2f)   // -0.52/s sudden reversal -> 0.268 (within 0.60/s gravity limit)
                t < 4.1f -> 0.268f
                t < 4.7f -> 0.268f + 0.90f * (t - 4.1f)  // +0.90/s upward dart -> 0.808
                else -> 0.808f
            }
        }
        assertHealthy("fast-dart-0.90/s", m, minRatio = 0.45f, maxErr = 0.13f, maxOvershoot = 0.14f)
    }
}
