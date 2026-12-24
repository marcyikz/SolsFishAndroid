package com.fishbot

import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

/**
 * Independent adversarial edge-case and regression tests for [FishingEngine] and [ReelController].
 */
class AdversarialRegressionTest {

    private fun packRgb(r: Int, g: Int, b: Int): Int =
        (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun fillRect(argb: IntArray, w: Int, h: Int, x1: Int, y1: Int, x2: Int, y2: Int, color: Int) {
        val cx1 = x1.coerceIn(0, w - 1)
        val cx2 = x2.coerceIn(0, w - 1)
        val cy1 = y1.coerceIn(0, h - 1)
        val cy2 = y2.coerceIn(0, h - 1)
        if (cx2 < cx1 || cy2 < cy1) return
        for (y in cy1..cy2) {
            val row = y * w
            for (x in cx1..cx2) argb[row + x] = color
        }
    }

    private fun argbToRgbaBuffer(argb: IntArray, w: Int, h: Int): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until w * h) {
            val px = argb[i]
            buf.put(((px ushr 16) and 0xFF).toByte())
            buf.put(((px ushr 8) and 0xFF).toByte())
            buf.put((px and 0xFF).toByte())
            buf.put(((px ushr 24) and 0xFF).toByte())
        }
        buf.rewind()
        return buf
    }

    private fun renderScaledFrame(
        w: Int,
        h: Int,
        playerNorm: Float,
        targetLeftNorm: Float,
        targetRightNorm: Float,
        targetColor: Int,
        countdownText: String = "10.5"
    ): ByteBuffer {
        val argb = IntArray(w * h) { packRgb(10, 14, 24) }
        val l = (0.340f * w).toInt()
        val r = (0.680f * w).toInt()
        val ty = (0.635f * h).toInt()
        val span = (r - l).coerceAtLeast(10)
        val halfH = (h * 0.018f).toInt().coerceAtLeast(7)

        fillRect(argb, w, h, l, ty - halfH, r, ty + halfH, packRgb(4, 5, 10))

        val tx1 = (l + targetLeftNorm.coerceIn(0f, 1f) * span).toInt()
        val tx2 = (l + targetRightNorm.coerceIn(0f, 1f) * span).toInt()
        fillRect(argb, w, h, tx1, ty - halfH, tx2, ty + halfH, targetColor)

        val px = (l + playerNorm.coerceIn(0f, 1f) * span).toInt().coerceIn(l, r)
        fillRect(argb, w, h, l, ty - halfH, px, ty + halfH, packRgb(30, 160, 170))
        val py1 = (ty - (0.060f * h).toInt()).coerceAtLeast(0)
        val py2 = (ty - (0.028f * h).toInt()).coerceAtLeast(py1 + 4)
        val ptrHalfW = (w * 0.0045f).toInt().coerceAtLeast(3)
        fillRect(argb, w, h, px - ptrHalfW, py1, px + ptrHalfW, py2, packRgb(240, 240, 240))

        val scale = (w / 960f).coerceAtLeast(0.5f)
        val center = (l + r) / 2
        val charW = (7 * scale).toInt().coerceAtLeast(4)
        val gapW = (3 * scale).toInt().coerceAtLeast(2)
        val totalW = countdownText.length * charW + (countdownText.length - 1) * gapW
        var cursorX = center - totalW / 2
        val glyphHalfH = (4 * scale).toInt().coerceAtLeast(3)
        val outlinePad = (1 * scale).toInt().coerceAtLeast(1)

        for (ch in countdownText) {
            if (ch == '.') {
                val dotY1 = ty + glyphHalfH - (2 * scale).toInt().coerceAtLeast(2)
                val dotY2 = ty + glyphHalfH
                fillRect(
                    argb, w, h,
                    cursorX - outlinePad, dotY1 - outlinePad,
                    cursorX + charW / 2 + outlinePad, dotY2 + outlinePad,
                    packRgb(12, 12, 16)
                )
                fillRect(argb, w, h, cursorX, dotY1, cursorX + charW / 2, dotY2, packRgb(235, 235, 235))
                cursorX += (charW / 2) + gapW
            } else {
                fillRect(
                    argb, w, h,
                    cursorX - outlinePad, ty - glyphHalfH - outlinePad,
                    cursorX + charW + outlinePad, ty + glyphHalfH + outlinePad,
                    packRgb(12, 12, 16)
                )
                fillRect(argb, w, h, cursorX, ty - glyphHalfH, cursorX + charW, ty + glyphHalfH, packRgb(235, 235, 235))
                cursorX += charW + gapW
            }
        }

        return argbToRgbaBuffer(argb, w, h)
    }

    private data class ScheduledTap(val startMs: Long, val durationMs: Long, var applied: Boolean = false)

    private class TapPhysicsModel(initialPos: Float) {
        var pos: Float = initialPos.coerceIn(0f, 1f)
            private set
        var vel: Float = 0f
            private set
        private var lastReleaseMs: Long = -100L
        private val gravityAccel = 1.20f
        private val dampingPerSec = 2.00f
        private val tapImpulse = 0.135f

        fun stepTick(nowMs: Long, dtMs: Long, pendingTaps: MutableList<ScheduledTap>) {
            val dtSec = dtMs / 1000f
            val it = pendingTaps.iterator()
            while (it.hasNext()) {
                val tap = it.next()
                if (!tap.applied && tap.startMs <= nowMs) {
                    tap.applied = true
                    val releaseGapMs = tap.startMs - lastReleaseMs
                    if (tap.durationMs in 12L..35L && releaseGapMs >= 8L) {
                        vel += tapImpulse
                    }
                    lastReleaseMs = tap.startMs + tap.durationMs
                    if (tap.startMs + tap.durationMs <= nowMs) it.remove()
                } else if (tap.applied && tap.startMs + tap.durationMs <= nowMs) {
                    it.remove()
                }
            }
            vel -= gravityAccel * dtSec
            vel *= (1f - dampingPerSec * dtSec).coerceAtLeast(0f)
            pos = (pos + vel * dtSec).coerceIn(0f, 1f)
            if ((pos <= 0f && vel < 0f) || (pos >= 1f && vel > 0f)) vel = 0f
        }
    }

    private data class SimSummary(
        val postLockInTargetRatio: Float,
        val meanAbsError: Float,
        val allDiscrete: Boolean,
        val alwaysActive: Boolean,
        val firstInactiveMsg: String
    )

    private fun runSim(
        durationMs: Long = 5000L,
        dtSequence: (tickIdx: Int) -> Long = { 25L },
        initialPlayerPos: Float = 0.20f,
        targetHalfWidth: Float = 0.08f,
        baseTapPeriodMs: Long = 34L,
        steadyWindowStartMs: Long = 1200L,
        busyRejectPredicate: (tickIdx: Int, nowMs: Long) -> Boolean = { _, _ -> false },
        scanProvider: ((nowMs: Long, playerPos: Float, targetCenter: Float, targetHalf: Float) -> MinigameScan)? = null,
        targetTrajectory: (nowMs: Long) -> Float
    ): SimSummary {
        val trackLeft = 326
        val trackRight = 652
        val trackSpan = trackRight - trackLeft

        val ctrl = ReelController()
        ctrl.reset()
        val physics = TapPhysicsModel(initialPlayerPos)
        val pendingTaps = mutableListOf<ScheduledTap>()
        var gestureBusyUntilMs = 0L

        var nowMs = 0L
        var tickIdx = 0
        var postTicks = 0
        var postInTarget = 0
        var errSum = 0f
        var allDiscrete = true
        var alwaysActive = true
        var firstInactiveMsg = ""

        while (nowMs <= durationMs) {
            val dtMs = if (tickIdx == 0) 0L else dtSequence(tickIdx)
            if (dtMs > 0L) {
                var rem = dtMs
                var subNow = nowMs - dtMs
                while (rem > 0L) {
                    val step = minOf(rem, 25L)
                    subNow += step
                    physics.stepTick(subNow, step, pendingTaps)
                    rem -= step
                }
            }

            val targetCenter = targetTrajectory(nowMs).coerceIn(0.05f, 0.95f)
            val scan = if (scanProvider != null) {
                scanProvider(nowMs, physics.pos, targetCenter, targetHalfWidth)
            } else {
                val px = (trackLeft + physics.pos * trackSpan).toInt().coerceIn(trackLeft, trackRight)
                val tl = (trackLeft + (targetCenter - targetHalfWidth).coerceIn(0f, 1f) * trackSpan).toInt()
                val tr = (trackLeft + (targetCenter + targetHalfWidth).coerceIn(0f, 1f) * trackSpan).toInt()
                    .coerceAtLeast(tl + 10)
                MinigameScan(px, tl, tr, trackLeft, trackRight, targetOccludedLeft = px >= tl - 4)
            }

            val decision = ctrl.step(scan, nowMs, baseTapPeriodMs, false)
            if (!decision.activeInMinigame) {
                if (alwaysActive) firstInactiveMsg = "t=$nowMs pos=${physics.pos} target=$targetCenter scan=$scan"
                alwaysActive = false
            }
            if (decision.shouldTap) {
                if (decision.tapDurationMs !in 20L..38L ||
                    decision.tapPeriodMs < 24L ||
                    decision.nextPauseMs < decision.tapDurationMs + 8L
                ) {
                    allDiscrete = false
                }
                val rejected = busyRejectPredicate(tickIdx, nowMs) || nowMs < gestureBusyUntilMs
                if (!rejected) {
                    ctrl.markTapDispatched(nowMs, decision)
                    for (k in 0 until decision.tapCount) {
                        pendingTaps.add(ScheduledTap(nowMs + k * decision.tapPeriodMs, decision.tapDurationMs))
                    }
                    gestureBusyUntilMs = nowMs + (decision.tapCount - 1) * decision.tapPeriodMs + decision.tapDurationMs
                }
            }

            if (nowMs >= steadyWindowStartMs) {
                postTicks++
                val absErr = abs(physics.pos - targetCenter)
                errSum += absErr
                if (absErr <= targetHalfWidth) postInTarget++
            }

            tickIdx++
            nowMs += dtSequence(tickIdx)
        }

        return SimSummary(
            postLockInTargetRatio = if (postTicks > 0) postInTarget.toFloat() / postTicks else 0f,
            meanAbsError = if (postTicks > 0) errSum / postTicks else 1f,
            allDiscrete = allDiscrete,
            alwaysActive = alwaysActive,
            firstInactiveMsg = firstInactiveMsg
        )
    }

    @Test
    fun baseTapPeriodRange_24to100ms_tracksStationaryRisingFalling() {
        for (p in listOf(24L, 34L, 60L, 100L)) {
            val stat = runSim(initialPlayerPos = 0.0f, baseTapPeriodMs = p) { 0.62f }
            val rising = runSim(durationMs = 4500L, initialPlayerPos = 0.25f, baseTapPeriodMs = p, steadyWindowStartMs = 500L) { t ->
                0.25f + 0.60f * (t / 4500f)
            }
            val falling = runSim(durationMs = 4500L, initialPlayerPos = 0.82f, baseTapPeriodMs = p, steadyWindowStartMs = 500L) { t ->
                0.82f - 0.62f * (t / 4500f)
            }
            assertTrue("baseTapPeriod=$p must stay discrete", stat.allDiscrete && rising.allDiscrete && falling.allDiscrete)
            assertTrue("baseTapPeriod=$p stationary ratio=${stat.postLockInTargetRatio}", stat.postLockInTargetRatio >= 0.70f)
            assertTrue("baseTapPeriod=$p rising ratio=${rising.postLockInTargetRatio}", rising.postLockInTargetRatio >= 0.60f)
            assertTrue("baseTapPeriod=$p falling ratio=${falling.postLockInTargetRatio}", falling.postLockInTargetRatio >= 0.65f)
        }
    }

    @Test
    fun boundaryTargets_moderateJitter_and_busyContention_trackReliably() {
        val leftWall = runSim(durationMs = 4500L, initialPlayerPos = 0.40f, targetHalfWidth = 0.06f, steadyWindowStartMs = 1500L) { 0.08f }
        val rightWall = runSim(durationMs = 4500L, initialPlayerPos = 0.50f, targetHalfWidth = 0.06f, steadyWindowStartMs = 1500L) { 0.92f }
        assertTrue("Left wall ratio=${leftWall.postLockInTargetRatio}", leftWall.postLockInTargetRatio >= 0.65f)
        assertTrue("Right wall ratio=${rightWall.postLockInTargetRatio}", rightWall.postLockInTargetRatio >= 0.65f)

        val modJitter = runSim(
            durationMs = 6000L,
            dtSequence = { idx -> if (idx % 10 == 0) 120L else if (idx % 2 == 0) 45L else 15L },
            initialPlayerPos = 0.15f,
            targetHalfWidth = 0.08f,
            steadyWindowStartMs = 1400L
        ) { 0.60f }
        assertTrue("Moderate jitter must stay active", modJitter.alwaysActive)
        assertTrue("Moderate jitter ratio=${modJitter.postLockInTargetRatio}", modJitter.postLockInTargetRatio >= 0.65f)

        val busyContention = runSim(
            durationMs = 5000L,
            initialPlayerPos = 0.0f,
            targetHalfWidth = 0.08f,
            steadyWindowStartMs = 1500L,
            busyRejectPredicate = { idx, _ -> idx % 5 in listOf(1, 3) }
        ) { 0.62f }
        assertTrue("Busy contention ratio=${busyContention.postLockInTargetRatio}", busyContention.postLockInTargetRatio >= 0.65f)
    }

    @Test
    fun multiResolution_solidCountdownAndAdjacentTarget_detectedAccurately() {
        for ((w, h) in listOf(960 to 432, 1024 to 472, 1280 to 720, 2400 to 1080)) {
            val l = (0.340f * w).toInt()
            val r = (0.680f * w).toInt()
            val span = r - l

            val buf105 = renderScaledFrame(w, h, 0.15f, 0.38f, 0.62f, packRgb(135, 95, 215), "10.5")
            val scan105 = FishingEngine.scanMinigame(buf105, w * 4, 4, w, h, 0.340f, 0.635f, 0.680f, 0.635f)
            val expectedSpan = (0.24f * span).toInt()
            val actualSpan = scan105.targetRight - scan105.targetLeft
            assertTrue("${w}x${h} under '10.5' hasTarget", scan105.hasTarget)
            assertTrue("${w}x${h} under '10.5' span=$actualSpan vs expected=$expectedSpan", abs(actualSpan - expectedSpan) <= (0.04f * span).toInt().coerceAtLeast(14))

            val buf28 = renderScaledFrame(w, h, 0.10f, 0.22f, 0.40f, packRgb(200, 160, 40), "2.8")
            val scan28 = FishingEngine.scanMinigame(buf28, w * 4, 4, w, h, 0.340f, 0.635f, 0.680f, 0.635f)
            assertTrue("${w}x${h} adjacent '2.8' hasTarget", scan28.hasTarget)
            assertTrue("${w}x${h} adjacent '2.8' must not absorb countdown", scan28.targetRight <= (l + r) / 2)
        }
    }

    @Test
    fun bug_2400x1080_hollowCountdownDigit_splitsTargetBlock() {
        val w = 2400
        val h = 1080
        val argb = IntArray(w * h) { packRgb(10, 14, 24) }
        val l = (0.340f * w).toInt()
        val r = (0.680f * w).toInt()
        val ty = (0.635f * h).toInt()
        val span = r - l
        val halfH = (h * 0.018f).toInt()

        fillRect(argb, w, h, l, ty - halfH, r, ty + halfH, packRgb(4, 5, 10))
        fillRect(argb, w, h, (l + 0.38f * span).toInt(), ty - halfH, (l + 0.62f * span).toInt(), ty + halfH, packRgb(135, 95, 215))
        val px = (l + 0.15f * span).toInt()
        fillRect(argb, w, h, l, ty - halfH, px, ty + halfH, packRgb(30, 160, 170))
        fillRect(argb, w, h, px - 8, ty - (0.06f * h).toInt(), px + 8, ty - (0.028f * h).toInt(), packRgb(240, 240, 240))

        // Hollow '0' at center (4px white vertical strokes, 12px dark interior at 2400x1080)
        val center = (l + r) / 2
        fillRect(argb, w, h, center - 14, ty - 12, center + 14, ty + 12, packRgb(12, 12, 16))
        fillRect(argb, w, h, center - 10, ty - 10, center - 6, ty + 10, packRgb(235, 235, 235))
        fillRect(argb, w, h, center + 6, ty - 10, center + 10, ty + 10, packRgb(235, 235, 235))

        val scan = FishingEngine.scanMinigameArgb(argb, w, h, 0.340f, 0.635f, 0.680f, 0.635f)
        val expectedSpan = (0.24f * span).toInt()
        val actualSpan = scan.targetRight - scan.targetLeft
        assertTrue(
            "Expected 2400x1080 target block across hollow countdown digit to preserve width (~$expectedSpan px), got $actualSpan px (${scan.targetLeft}..${scan.targetRight})",
            abs(actualSpan - expectedSpan) <= (0.05f * span).toInt()
        )
    }

    @Test
    fun bug_whiteGrayTargetInCenterCountdownZone_isNotDetected() {
        val buf = renderScaledFrame(960, 432, 0.15f, 0.42f, 0.58f, packRgb(185, 185, 190), "6.3")
        val scan = FishingEngine.scanMinigame(buf, 960 * 4, 4, 960, 432, 0.340f, 0.635f, 0.680f, 0.635f)
        assertTrue(
            "Expected white/gray target block centered at 0.42..0.58 to be detected, got hasTarget=${scan.hasTarget} targetPct=${scan.targetPct}",
            scan.hasTarget && scan.targetPct in 45..55
        )

        // Ensure center countdown glyphs alone (no target block) do NOT trigger a false target
        val noTargetBuf = renderScaledFrame(960, 432, 0.15f, 0.0f, 0.0f, packRgb(4, 5, 10), "10.5")
        val noTargetScan = FishingEngine.scanMinigame(noTargetBuf, 960 * 4, 4, 960, 432, 0.340f, 0.635f, 0.680f, 0.635f)
        assertTrue(
            "Countdown glyphs alone must not register as a false target, got $noTargetScan",
            !noTargetScan.hasTarget
        )
    }

    @Test
    fun bug_opaqueCyanSelfOcclusion_fallingAndNarrowTargets_abortsMinigameMidFlight() {
        // 1. Falling target (0.82 -> 0.20) starting with player at 0.85 inside target [0.74..0.90]
        val fallingE2E = runSim(
            durationMs = 4500L,
            initialPlayerPos = 0.85f,
            targetHalfWidth = 0.08f,
            steadyWindowStartMs = 500L,
            scanProvider = { _, pPos, tCenter, tHalf ->
                val buf = renderScaledFrame(960, 432, pPos, tCenter - tHalf, tCenter + tHalf, packRgb(200, 160, 40), "3.5")
                FishingEngine.scanMinigame(buf, 960 * 4, 4, 960, 432, 0.340f, 0.635f, 0.680f, 0.635f)
            }
        ) { t -> 0.82f - 0.62f * (t / 4500f) }
        assertTrue(
            "Falling E2E with opaque cyan bar must stay activeInMinigame while player indicator is visible (${fallingE2E.firstInactiveMsg})",
            fallingE2E.alwaysActive
        )
        assertTrue("Falling E2E must stay discrete", fallingE2E.allDiscrete)
        assertTrue(
            "Falling E2E alignment >= 0.70 expected, got ${fallingE2E.postLockInTargetRatio} (err=${fallingE2E.meanAbsError})",
            fallingE2E.postLockInTargetRatio >= 0.70f
        )

        // 2. Narrow stationary target (halfWidth = 0.03) where hovering near center covers >70% with cyan
        val narrowE2E = runSim(
            durationMs = 5000L,
            initialPlayerPos = 0.20f,
            targetHalfWidth = 0.03f,
            steadyWindowStartMs = 1500L,
            scanProvider = { _, pPos, tCenter, tHalf ->
                val buf = renderScaledFrame(960, 432, pPos, tCenter - tHalf, tCenter + tHalf, packRgb(200, 160, 40), "3.5")
                FishingEngine.scanMinigame(buf, 960 * 4, 4, 960, 432, 0.340f, 0.635f, 0.680f, 0.635f)
            }
        ) { 0.62f }
        assertTrue(
            "Narrow target E2E with opaque cyan bar must stay activeInMinigame (${narrowE2E.firstInactiveMsg})",
            narrowE2E.alwaysActive
        )
        assertTrue("Narrow E2E must stay discrete", narrowE2E.allDiscrete)
        assertTrue(
            "Narrow E2E meanAbsError <= 0.045 expected, got ${narrowE2E.meanAbsError} (ratio=${narrowE2E.postLockInTargetRatio})",
            narrowE2E.meanAbsError <= 0.045f
        )
    }
}
