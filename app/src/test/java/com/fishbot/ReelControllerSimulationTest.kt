package com.fishbot

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class ReelControllerSimulationTest {

    private data class ScheduledTap(
        val startMs: Long,
        val durationMs: Long,
        var applied: Boolean = false
    )

    private data class SimulationMetrics(
        val totalTaps: Int,
        val tapsPerSec: Float,
        val steadyTapsPerSec: Float,
        val postLockInTargetRatio: Float,
        val meanAbsError: Float,
        val finalPos: Float,
        val allDecisionsDiscrete: Boolean,
        val alwaysActive: Boolean,
        val firstInactiveInfo: String = ""
    )

    private class TapPhysicsModel(
        initialPos: Float,
        private val reverseControl: Boolean = false
    ) {
        var pos: Float = initialPos.coerceIn(0f, 1f)
            private set
        var vel: Float = 0f
            private set
        private var lastReleaseMs: Long = -100L

        private val gravityAccel = 1.20f
        private val dampingPerSec = 2.00f
        private val tapImpulse = 0.135f

        fun stepTick(
            nowMs: Long,
            dtMs: Long,
            pendingTaps: MutableList<ScheduledTap>,
            sustainedHoldActive: Boolean = false
        ) {
            val dtSec = dtMs / 1000f

            // Process any tap starts inside (prevMs, nowMs]
            val it = pendingTaps.iterator()
            while (it.hasNext()) {
                val tap = it.next()
                if (!tap.applied && tap.startMs <= nowMs) {
                    tap.applied = true
                    val releaseGapMs = tap.startMs - lastReleaseMs
                    // Only discrete tap-and-release (12..35ms, >=8ms release gap) climbs/pushes;
                    // sustained holds (>35ms) fail to climb and drop under gravity.
                    if (tap.durationMs in 12L..35L && releaseGapMs >= 8L && !sustainedHoldActive) {
                        vel += if (reverseControl) -tapImpulse else tapImpulse
                    }
                    lastReleaseMs = tap.startMs + tap.durationMs
                    if (tap.startMs + tap.durationMs <= nowMs) {
                        it.remove()
                    }
                } else if (tap.applied && tap.startMs + tap.durationMs <= nowMs) {
                    it.remove()
                }
            }

            // Gravity pulls toward 0.0 in normal mode, or toward 1.0 in reverseControl mode
            val gravDir = if (reverseControl) 1f else -1f
            vel += gravDir * gravityAccel * dtSec
            if (sustainedHoldActive) {
                // Holding continuously accelerates bar drop in Sol's RNG mobile fishing
                vel += gravDir * 0.80f * dtSec
            }
            vel *= (1f - dampingPerSec * dtSec).coerceAtLeast(0f)
            pos = (pos + vel * dtSec).coerceIn(0f, 1f)
            if ((pos <= 0f && vel < 0f) || (pos >= 1f && vel > 0f)) {
                vel = 0f
            }
        }
    }

    private fun runClosedLoopSimulation(
        durationMs: Long,
        dtMs: Long = 25L,
        initialPlayerPos: Float,
        targetHalfWidth: Float = 0.08f,
        reverseControl: Boolean = false,
        baseTapPeriodMs: Long = 34L,
        steadyWindowStartMs: Long = 1200L,
        targetTrajectory: (nowMs: Long) -> Float,
        scanProvider: ((nowMs: Long, playerPos: Float, targetCenter: Float, targetHalf: Float) -> MinigameScan)? = null
    ): SimulationMetrics {
        val trackLeft = 326
        val trackRight = 652
        val trackSpan = trackRight - trackLeft

        val controller = ReelController()
        controller.reset()

        val physics = TapPhysicsModel(initialPlayerPos, reverseControl)
        val pendingTaps = mutableListOf<ScheduledTap>()
        var gestureBusyUntilMs = 0L

        var totalTaps = 0
        var steadyTaps = 0
        var postLockTicks = 0
        var postLockInTarget = 0
        var errSum = 0f
        var allDiscrete = true
        var alwaysActive = true
        var firstInactiveInfo = ""

        var nowMs = 0L
        while (nowMs <= durationMs) {
            if (nowMs > 0L) {
                physics.stepTick(nowMs, dtMs, pendingTaps)
            }

            val targetCenter = targetTrajectory(nowMs).coerceIn(0.05f, 0.95f)
            val scan = if (scanProvider != null) {
                scanProvider(nowMs, physics.pos, targetCenter, targetHalfWidth)
            } else {
                val px = (trackLeft + physics.pos * trackSpan).toInt().coerceIn(trackLeft, trackRight)
                val tl = (trackLeft + (targetCenter - targetHalfWidth).coerceIn(0f, 1f) * trackSpan).toInt()
                val tr = (trackLeft + (targetCenter + targetHalfWidth).coerceIn(0f, 1f) * trackSpan).toInt()
                    .coerceAtLeast(tl + 10)
                MinigameScan(
                    playerX = px,
                    targetLeft = tl,
                    targetRight = tr,
                    trackLeft = trackLeft,
                    trackRight = trackRight,
                    targetOccludedLeft = px >= tl - 4
                )
            }

            val decision = controller.step(scan, nowMs, baseTapPeriodMs, reverseControl)
            if (!decision.activeInMinigame) {
                if (alwaysActive) {
                    firstInactiveInfo = "t=$nowMs pos=${physics.pos} target=$targetCenter scan=$scan"
                }
                alwaysActive = false
            }

            if (decision.shouldTap) {
                if (decision.tapDurationMs !in 20L..38L ||
                    decision.tapPeriodMs < 24L ||
                    decision.nextPauseMs < decision.tapDurationMs + 8L ||
                    decision.tapCount !in 1..3
                ) {
                    allDiscrete = false
                }
                if (nowMs >= gestureBusyUntilMs) {
                    controller.markTapDispatched(nowMs, decision)
                    for (k in 0 until decision.tapCount) {
                        pendingTaps.add(
                            ScheduledTap(
                                startMs = nowMs + k * decision.tapPeriodMs,
                                durationMs = decision.tapDurationMs
                            )
                        )
                    }
                    gestureBusyUntilMs =
                        nowMs + (decision.tapCount - 1) * decision.tapPeriodMs + decision.tapDurationMs
                    totalTaps += decision.tapCount
                    if (nowMs >= steadyWindowStartMs) {
                        steadyTaps += decision.tapCount
                    }
                }
            }

            if (nowMs >= steadyWindowStartMs) {
                postLockTicks++
                val absErr = abs(physics.pos - targetCenter)
                errSum += absErr
                if (absErr <= targetHalfWidth) {
                    postLockInTarget++
                }
            }

            nowMs += dtMs
        }

        val totalSec = durationMs / 1000f
        val steadySec = ((durationMs - steadyWindowStartMs).coerceAtLeast(1L)) / 1000f
        return SimulationMetrics(
            totalTaps = totalTaps,
            tapsPerSec = totalTaps / totalSec,
            steadyTapsPerSec = steadyTaps / steadySec,
            postLockInTargetRatio = if (postLockTicks > 0) postLockInTarget.toFloat() / postLockTicks else 0f,
            meanAbsError = if (postLockTicks > 0) errSum / postLockTicks else 1f,
            finalPos = physics.pos,
            allDecisionsDiscrete = allDiscrete,
            alwaysActive = alwaysActive,
            firstInactiveInfo = firstInactiveInfo
        )
    }

    private fun packRgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun renderMinigameFrameRgba(
        w: Int,
        h: Int,
        playerNorm: Float,
        targetLeftNorm: Float,
        targetRightNorm: Float,
        targetColor: Int,
        countdownTextCols: Int = 14
    ): ByteBuffer {
        val argb = IntArray(w * h) { packRgb(10, 14, 24) }
        val l = (0.340f * w).toInt()
        val r = (0.680f * w).toInt()
        val ty = (0.635f * h).toInt()
        val span = r - l
        val halfH = (h * 0.018f).toInt().coerceAtLeast(7)

        fun fill(x1: Int, y1: Int, x2: Int, y2: Int, color: Int) {
            val cx1 = x1.coerceIn(0, w - 1)
            val cx2 = x2.coerceIn(0, w - 1)
            val cy1 = y1.coerceIn(0, h - 1)
            val cy2 = y2.coerceIn(0, h - 1)
            for (y in cy1..cy2) {
                val row = y * w
                for (x in cx1..cx2) argb[row + x] = color
            }
        }

        // Dark track
        fill(l, ty - halfH, r, ty + halfH, packRgb(4, 5, 10))

        // Colored target block
        val tx1 = (l + targetLeftNorm.coerceIn(0f, 1f) * span).toInt()
        val tx2 = (l + targetRightNorm.coerceIn(0f, 1f) * span).toInt()
        fill(tx1, ty - halfH, tx2, ty + halfH, targetColor)

        // Cyan player bar + white diamond pointer
        val px = (l + playerNorm.coerceIn(0f, 1f) * span).toInt()
        fill(l, ty - halfH, px, ty + halfH, packRgb(30, 160, 170))
        val py1 = (ty - (0.060f * h).toInt()).coerceAtLeast(0)
        val py2 = (ty - (0.028f * h).toInt()).coerceAtLeast(py1 + 4)
        fill(px - 4, py1, px + 4, py2, packRgb(240, 240, 240))

        // Center white countdown text ("3.5") as realistic thin strokes rather than a solid opaque block
        val center = (l + r) / 2
        val strokeOffsets = intArrayOf(-countdownTextCols + 2, -countdownTextCols + 6, -1, 5, countdownTextCols - 4)
        for (dx in strokeOffsets) {
            fill(center + dx, ty - 2, center + dx + 2, ty + 2, packRgb(235, 235, 235))
        }

        val buf = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until w * h) {
            val c = argb[i]
            buf.put(((c ushr 16) and 0xFF).toByte())
            buf.put(((c ushr 8) and 0xFF).toByte())
            buf.put((c and 0xFF).toByte())
            buf.put(((c ushr 24) and 0xFF).toByte())
        }
        buf.rewind()
        return buf
    }

    @Test
    fun physicsModel_sustainedHoldDrops_whileDiscreteTapsClimb() {
        val dtMs = 25L

        // Sustained hold (>35ms / continuous hold) fails to climb and stays near 0.0
        val holdPhysics = TapPhysicsModel(initialPos = 0.50f)
        val holdTaps = mutableListOf<ScheduledTap>()
        for (t in dtMs..3000L step dtMs) {
            if (t % 75L == 0L) {
                holdTaps.add(ScheduledTap(startMs = t, durationMs = 60L))
            }
            holdPhysics.stepTick(t, dtMs, holdTaps, sustainedHoldActive = true)
        }
        assertTrue("Sustained hold should drop bar toward 0, got ${holdPhysics.pos}", holdPhysics.pos < 0.05f)

        // Discrete taps (17ms pulse every 34ms) climb reliably toward 1.0
        val tapPhysics = TapPhysicsModel(initialPos = 0.0f)
        val discreteTaps = mutableListOf<ScheduledTap>()
        var nextTap = 0L
        for (t in dtMs..2000L step dtMs) {
            while (nextTap <= t) {
                discreteTaps.add(ScheduledTap(startMs = nextTap, durationMs = 17L))
                nextTap += 34L
            }
            tapPhysics.stepTick(t, dtMs, discreteTaps, sustainedHoldActive = false)
        }
        assertTrue("Discrete taps should climb above 0.75, got ${tapPhysics.pos}", tapPhysics.pos > 0.75f)
    }

    @Test
    fun closedLoop_stationaryRisingFalling_andCadenceAdaptation() {
        // 1. Stationary target at 0.62
        val stationary = runClosedLoopSimulation(
            durationMs = 5000L,
            initialPlayerPos = 0.0f,
            targetHalfWidth = 0.08f,
            steadyWindowStartMs = 1400L,
            targetTrajectory = { 0.62f }
        )
        assertTrue("Stationary decisions must be strictly discrete", stationary.allDecisionsDiscrete)
        assertTrue("Stationary must stay active in minigame", stationary.alwaysActive)
        assertTrue(
            "Stationary post-lock alignment >= 0.75 expected, got ${stationary.postLockInTargetRatio}",
            stationary.postLockInTargetRatio >= 0.75f
        )
        assertTrue("Stationary mean error <= 0.06 expected, got ${stationary.meanAbsError}", stationary.meanAbsError <= 0.06f)

        // 2. Rising target (0.25 -> 0.85 over 4500ms)
        val rising = runClosedLoopSimulation(
            durationMs = 4500L,
            initialPlayerPos = 0.25f,
            targetHalfWidth = 0.085f,
            steadyWindowStartMs = 500L,
            targetTrajectory = { nowMs -> 0.25f + 0.60f * (nowMs / 4500f) }
        )
        assertTrue("Rising decisions must be strictly discrete", rising.allDecisionsDiscrete)
        assertTrue("Rising must stay active in minigame", rising.alwaysActive)
        assertTrue(
            "Rising post-lock alignment >= 0.70 expected, got ${rising.postLockInTargetRatio}",
            rising.postLockInTargetRatio >= 0.70f
        )

        // 3. Falling target (0.82 -> 0.20 over 4500ms)
        val falling = runClosedLoopSimulation(
            durationMs = 4500L,
            initialPlayerPos = 0.82f,
            targetHalfWidth = 0.085f,
            steadyWindowStartMs = 500L,
            targetTrajectory = { nowMs -> 0.82f - 0.62f * (nowMs / 4500f) }
        )
        assertTrue("Falling decisions must be strictly discrete", falling.allDecisionsDiscrete)
        assertTrue("Falling must stay active in minigame", falling.alwaysActive)
        assertTrue(
            "Falling post-lock alignment >= 0.70 expected, got ${falling.postLockInTargetRatio}",
            falling.postLockInTargetRatio >= 0.70f
        )

        // Cadence adaptation: rising > stationary hover > falling
        assertTrue(
            "Expected rising tap rate (${rising.steadyTapsPerSec}) > stationary hover (${stationary.steadyTapsPerSec})",
            rising.steadyTapsPerSec > stationary.steadyTapsPerSec
        )
        assertTrue(
            "Expected stationary hover tap rate (${stationary.steadyTapsPerSec}) > falling (${falling.steadyTapsPerSec})",
            stationary.steadyTapsPerSec > falling.steadyTapsPerSec
        )
    }

    @Test
    fun closedLoop_fastReversingTarget() {
        // Sweeps 0.20 <-> 0.85 smoothly with period 4.2s over 6 seconds
        val reversing = runClosedLoopSimulation(
            durationMs = 6000L,
            initialPlayerPos = 0.525f,
            targetHalfWidth = 0.095f,
            steadyWindowStartMs = 600L,
            targetTrajectory = { nowMs ->
                val tSec = nowMs / 1000.0
                (0.525 + 0.325 * sin(2.0 * PI * tSec / 4.2)).toFloat()
            }
        )
        assertTrue("Fast-reversing decisions must be strictly discrete", reversing.allDecisionsDiscrete)
        assertTrue("Fast-reversing must stay active in minigame", reversing.alwaysActive)
        assertTrue(
            "Fast-reversing alignment >= 0.65 expected, got ${reversing.postLockInTargetRatio}",
            reversing.postLockInTargetRatio >= 0.65f
        )
        assertTrue(
            "Fast-reversing mean error <= 0.08 expected, got ${reversing.meanAbsError}",
            reversing.meanAbsError <= 0.08f
        )
    }

    @Test
    fun closedLoop_colorChangingTarget_endToEndWithFishingEngine() {
        val w = 960
        val h = 432
        val colorPalette = intArrayOf(
            packRgb(195, 155, 38),  // gold
            packRgb(135, 95, 215),  // purple
            packRgb(45, 195, 85),   // green
            packRgb(215, 55, 55),   // red
            packRgb(55, 110, 235),  // blue
            packRgb(200, 200, 205)  // white
        )

        val e2e = runClosedLoopSimulation(
            durationMs = 6000L,
            initialPlayerPos = 0.20f,
            targetHalfWidth = 0.09f,
            steadyWindowStartMs = 1200L,
            targetTrajectory = { nowMs ->
                val tSec = nowMs / 1000f
                when {
                    tSec < 1.0f -> 0.42f
                    tSec < 2.0f -> 0.42f + 0.20f * (tSec - 1.0f)
                    tSec < 3.0f -> 0.62f + 0.14f * (tSec - 2.0f)
                    tSec < 4.0f -> 0.76f - 0.16f * (tSec - 3.0f)
                    tSec < 5.0f -> 0.60f + 0.14f * (tSec - 4.0f)
                    else -> 0.74f + 0.10f * (tSec - 5.0f)
                }
            },
            scanProvider = { nowMs, playerPos, targetCenter, targetHalf ->
                val colorIdx = ((nowMs / 1000L).toInt()).coerceIn(0, colorPalette.lastIndex)
                val buf = renderMinigameFrameRgba(
                    w = w,
                    h = h,
                    playerNorm = playerPos,
                    targetLeftNorm = targetCenter - targetHalf,
                    targetRightNorm = targetCenter + targetHalf,
                    targetColor = colorPalette[colorIdx]
                )
                FishingEngine.scanMinigame(
                    buf, w * 4, 4, w, h,
                    0.340f, 0.635f, 0.680f, 0.635f
                )
            }
        )

        assertTrue("End-to-end decisions must be strictly discrete", e2e.allDecisionsDiscrete)
        assertTrue(
            "End-to-end minigame tracking must stay active across color switches & center text (${e2e.firstInactiveInfo})",
            e2e.alwaysActive
        )
        assertTrue(
            "End-to-end alignment >= 0.65 expected, got ${e2e.postLockInTargetRatio}",
            e2e.postLockInTargetRatio >= 0.65f
        )
        assertTrue(
            "End-to-end mean error <= 0.08 expected, got ${e2e.meanAbsError}",
            e2e.meanAbsError <= 0.08f
        )
    }

    @Test
    fun closedLoop_reverseControl_and_occlusionHoldoverBehavior() {
        val reversed = runClosedLoopSimulation(
            durationMs = 4500L,
            initialPlayerPos = 0.90f,
            targetHalfWidth = 0.08f,
            reverseControl = true,
            steadyWindowStartMs = 1300L,
            targetTrajectory = { 0.38f }
        )
        assertTrue("Reverse control decisions must be strictly discrete", reversed.allDecisionsDiscrete)
        assertTrue("Reverse control must stay active in minigame", reversed.alwaysActive)
        assertTrue(
            "Reverse control alignment >= 0.70 expected, got ${reversed.postLockInTargetRatio}",
            reversed.postLockInTargetRatio >= 0.70f
        )

        // Verify 450ms target-loss holdover keeps minigame active briefly and exits after > 450ms
        val ctrl = ReelController()
        val seenScan = MinigameScan(playerX = 400, targetLeft = 480, targetRight = 540, trackLeft = 326, trackRight = 652)
        val missingTargetScan = MinigameScan(playerX = 410, targetLeft = -1, targetRight = -1, trackLeft = 326, trackRight = 652)

        assertTrue(ctrl.step(seenScan, 1000L, 34L, false).activeInMinigame)
        assertTrue(
            "Brief 300ms target occlusion should hold over activeInMinigame",
            ctrl.step(missingTargetScan, 1300L, 34L, false).activeInMinigame
        )
        assertFalse(
            "Missing target > 450ms should end activeInMinigame",
            ctrl.step(missingTargetScan, 1600L, 34L, false).activeInMinigame
        )
    }
}
