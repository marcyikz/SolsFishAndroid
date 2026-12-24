package com.fishbot

import kotlin.math.exp
import kotlin.math.roundToLong

/**
 * Discrete tap-and-release output from [ReelController.step].
 */
data class TapDecision(
    val shouldTap: Boolean,
    val tapCount: Int,             // 1..3 discrete taps; 0 when shouldTap == false
    val tapDurationMs: Long,       // strictly discrete: 16L..24L (NEVER a sustained hold)
    val tapPeriodMs: Long,         // >= 26L; inter-tap period guaranteeing >= 10ms release gap
    val nextPauseMs: Long,         // minimum cooldown after burst/tap before next tap (30L..125L for single taps)
    val activeInMinigame: Boolean,
    val playerNorm: Float,         // 0..1 along track (or -1f if unknown)
    val targetNorm: Float,         // 0..1 along track (or -1f if unknown)
    val targetVelPerSec: Float,    // estimated normalized target velocity (units/sec)
    val errorNorm: Float           // signed effective control error (target - creditedPlayer, flipped if reverseControl)
)

/**
 * Pure-Kotlin closed-loop discrete tap-and-release controller for the Sol's RNG fishing minigame.
 *
 * Models in-flight tap impulses (`inFlightCredit`) to compensate for 100-150ms MediaProjection +
 * AccessibilityService round-trip latency on real Android devices while immediately subtracting
 * observed forward bar progress so zero-latency simulations also track with tight precision.
 */
class ReelController {

    companion object {
        private const val DEFAULT_HALF_NORM = 0.075f
        private const val MIN_HALF_NORM = 0.025f
        private const val MAX_HALF_NORM = 0.20f
        private const val WIDTH_EMA_ALPHA = 0.25f
        private const val TARGET_HOLDOVER_MS = 550L

        private const val PLAYER_VEL_EMA_ALPHA = 0.35f
        private const val TARGET_VEL_EMA_ALPHA = 0.55f
        private const val UP_PLAYER_LOOKAHEAD_SEC = 0.145f
        private const val DOWN_PLAYER_LOOKAHEAD_SEC = 0.135f
        private const val UP_COAST_STOP_COEFF = 0.22f
        private const val TARGET_LOOKAHEAD_SEC = 0.145f

        private const val IMPULSE_PER_TAP = 0.030f
        private const val MAX_IN_FLIGHT_CREDIT = 0.10f
        private const val CREDIT_DECAY_TAU_MS = 85f

        private const val MIN_TAP_DURATION_MS = 20L
        private const val MAX_TAP_DURATION_MS = 24L
        private const val MIN_RELEASE_GAP_MS = 10L

        private const val HOVER_DRIVE = 0.50f
        private const val MIN_TAP_DRIVE = 0.14f
        private const val K_P = 6.2f
        private const val K_V = 1.45f
        private const val K_CLOSING = 0.65f
    }

    private var inMinigame = false
    private var lastPlayerNorm = -1f
    private var playerVel = 0f
    private var lastTargetNorm = -1f
    private var targetVel = 0f
    private var estimatedTargetHalfNorm = DEFAULT_HALF_NORM
    private var hasWidthEstimate = false
    private var lastFrameMs = 0L
    private var lastTargetSeenMs = 0L
    private var lastTapDispatchedMs = 0L
    private var nextAllowedTapMs = 0L
    private var inFlightCredit = 0f
    private var lastCreditUpdateMs = 0L

    fun reset() {
        inMinigame = false
        lastPlayerNorm = -1f
        playerVel = 0f
        lastTargetNorm = -1f
        targetVel = 0f
        estimatedTargetHalfNorm = DEFAULT_HALF_NORM
        hasWidthEstimate = false
        lastFrameMs = 0L
        lastTargetSeenMs = 0L
        lastTapDispatchedMs = 0L
        nextAllowedTapMs = 0L
        inFlightCredit = 0f
        lastCreditUpdateMs = 0L
    }

    private fun decayInFlightCredit(nowMs: Long) {
        if (lastCreditUpdateMs > 0L && nowMs > lastCreditUpdateMs) {
            val dtMs = (nowMs - lastCreditUpdateMs).toFloat()
            inFlightCredit *= exp(-dtMs / CREDIT_DECAY_TAU_MS)
            if (inFlightCredit < 1e-4f) inFlightCredit = 0f
        }
        lastCreditUpdateMs = nowMs
    }

    fun step(
        scan: MinigameScan,
        nowMs: Long,
        baseTapPeriodMs: Long = 34L,
        reverseControl: Boolean = false
    ): TapDecision {
        val basePeriod = baseTapPeriodMs.coerceIn(24L, 120L)
        val tapDurationMs = (basePeriod * 3L / 5L).coerceIn(MIN_TAP_DURATION_MS, MAX_TAP_DURATION_MS)
        val minTapPeriod = maxOf(basePeriod.coerceIn(26L, 36L), tapDurationMs + MIN_RELEASE_GAP_MS)
        val minPauseFallback = maxOf(30L, tapDurationMs + MIN_RELEASE_GAP_MS)

        decayInFlightCredit(nowMs)

        val trackSpan = (scan.trackRight - scan.trackLeft).coerceAtLeast(10).toFloat()
        val playerNorm = if (scan.hasPlayer) {
            ((scan.playerX - scan.trackLeft) / trackSpan).coerceIn(0f, 1f)
        } else {
            -1f
        }

        // End minigame if both player and target are missing
        if (!scan.hasPlayer && !scan.hasTarget) {
            if (inMinigame) reset()
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = false,
                playerNorm = -1f,
                targetNorm = -1f,
                targetVelPerSec = 0f,
                errorNorm = 0f
            )
        }

        val dtSec = if (lastFrameMs > 0L) (nowMs - lastFrameMs) / 1000f else 0f
        if (lastFrameMs > 0L && dtSec > 0.25f) {
            playerVel = 0f
            targetVel = 0f
        }

        val targetNorm: Float
        if (scan.hasTarget) {
            val observedHalfNorm = (scan.targetRight - scan.targetLeft) / (2f * trackSpan)
            val targetCenterPx: Float
            if (!scan.targetOccludedLeft) {
                val clampedObs = observedHalfNorm.coerceIn(MIN_HALF_NORM, MAX_HALF_NORM)
                estimatedTargetHalfNorm = if (!hasWidthEstimate) {
                    clampedObs
                } else {
                    (estimatedTargetHalfNorm * (1f - WIDTH_EMA_ALPHA) + clampedObs * WIDTH_EMA_ALPHA)
                        .coerceIn(MIN_HALF_NORM, MAX_HALF_NORM)
                }
                hasWidthEstimate = true
                targetCenterPx = scan.targetCenter
            } else if (hasWidthEstimate && observedHalfNorm < estimatedTargetHalfNorm * 0.90f) {
                targetCenterPx = (scan.targetRight - estimatedTargetHalfNorm * trackSpan)
                    .coerceIn(scan.trackLeft.toFloat(), scan.trackRight.toFloat())
            } else {
                targetCenterPx = scan.targetCenter
            }
            targetNorm = ((targetCenterPx - scan.trackLeft) / trackSpan).coerceIn(0f, 1f)
            lastTargetSeenMs = nowMs
        } else if (inMinigame && scan.hasPlayer && lastTargetNorm >= 0f) {
            val missingMs = nowMs - lastTargetSeenMs
            val cyanCoveringTarget = playerNorm >= lastTargetNorm - estimatedTargetHalfNorm * 1.15f
            if (missingMs <= TARGET_HOLDOVER_MS || (cyanCoveringTarget && missingMs <= 2500L)) {
                val dtHold = if (lastFrameMs > 0L) ((nowMs - lastFrameMs).coerceIn(0L, 250L) / 1000f) else 0f
                val holdVel = if (cyanCoveringTarget && missingMs > 180L) {
                    minOf(targetVel, -0.22f)
                } else {
                    targetVel
                }
                targetNorm = (lastTargetNorm + holdVel * dtHold).coerceIn(0f, 1f)
            } else {
                reset()
                return TapDecision(
                    shouldTap = false,
                    tapCount = 0,
                    tapDurationMs = tapDurationMs,
                    tapPeriodMs = minTapPeriod,
                    nextPauseMs = minPauseFallback,
                    activeInMinigame = false,
                    playerNorm = playerNorm,
                    targetNorm = -1f,
                    targetVelPerSec = 0f,
                    errorNorm = 0f
                )
            }
        } else {
            if (inMinigame) reset()
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = false,
                playerNorm = playerNorm,
                targetNorm = -1f,
                targetVelPerSec = 0f,
                errorNorm = 0f
            )
        }

        // Subtract observed bar progress in the tap direction from inFlightCredit
        if (scan.hasPlayer && lastPlayerNorm >= 0f) {
            val tapDirProgress = if (reverseControl) {
                lastPlayerNorm - playerNorm
            } else {
                playerNorm - lastPlayerNorm
            }
            if (tapDirProgress > 0f) {
                inFlightCredit = (inFlightCredit - tapDirProgress).coerceAtLeast(0f)
            }
        }

        if (dtSec in 0.005f..0.25f) {
            if (scan.hasPlayer && lastPlayerNorm >= 0f) {
                val rawPlayerVel = ((playerNorm - lastPlayerNorm) / dtSec).coerceIn(-1.2f, 1.2f)
                playerVel = (playerVel * (1f - PLAYER_VEL_EMA_ALPHA) + rawPlayerVel * PLAYER_VEL_EMA_ALPHA)
                    .coerceIn(-1.2f, 1.2f)
            }
            if (scan.hasTarget && lastTargetNorm >= 0f) {
                val rawTargetVel = (targetNorm - lastTargetNorm) / dtSec
                targetVel = (targetVel * (1f - TARGET_VEL_EMA_ALPHA) + rawTargetVel * TARGET_VEL_EMA_ALPHA)
                    .coerceIn(-2.5f, 2.5f)
            }
        }

        if (scan.hasPlayer) lastPlayerNorm = playerNorm
        lastTargetNorm = targetNorm
        lastFrameMs = nowMs
        inMinigame = true

        if (!scan.hasPlayer) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = -1f,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = 0f
            )
        }

        val effTargetVel = if (reverseControl) -targetVel else targetVel
        val effPlayerVel = if (reverseControl) -playerVel else playerVel

        // When in-flight taps are already pending, shield against stale pre-tap falling velocity
        val creditShield = (1f - (inFlightCredit / IMPULSE_PER_TAP)).coerceIn(0f, 1f)
        val playerLookaheadSec = if (effPlayerVel >= 0f) {
            UP_PLAYER_LOOKAHEAD_SEC
        } else {
            DOWN_PLAYER_LOOKAHEAD_SEC * creditShield
        }

        // Account for upward coasting stopping distance (~v^2) so high-speed dart chases brake cleanly
        val coastNorm = if (effPlayerVel > 0f) {
            val dist = UP_COAST_STOP_COEFF * effPlayerVel * effPlayerVel
            if (reverseControl) -dist else dist
        } else {
            0f
        }
        val predPlayer = (playerNorm + playerVel * playerLookaheadSec + coastNorm).coerceIn(0f, 1f)
        val targetMin = minOf(targetNorm, estimatedTargetHalfNorm)
        val targetMax = maxOf(targetNorm, 1f - estimatedTargetHalfNorm)
        val predTarget = (targetNorm + targetVel * TARGET_LOOKAHEAD_SEC).coerceIn(targetMin, targetMax)
        val creditedPlayer = if (reverseControl) {
            (predPlayer - inFlightCredit).coerceIn(0f, 1f)
        } else {
            (predPlayer + inFlightCredit).coerceIn(0f, 1f)
        }

        // Uncredited error for fast-climb detection so inFlightCredit never throttles climbing from far behind
        val rawPosErr = predTarget - predPlayer
        val err = if (reverseControl) -rawPosErr else rawPosErr

        // Credited error for smart braking & hovering near/inside target
        val rawCreditedErr = predTarget - creditedPlayer
        val effectiveErr = if (reverseControl) -rawCreditedErr else rawCreditedErr

        if (nowMs < nextAllowedTapMs) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // 1. Strict release at/above target center unless target is racing upward
        if (effectiveErr <= 0f && effTargetVel <= 0.22f) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // Fast-rising target chase: do not let inFlightCredit throttle chasing a darting target
        val fastChase = effTargetVel > 0.30f && err > 0.05f

        // Even for a fast-rising target (effTargetVel > 0.22f), never tap beyond a tiny velocity lead
        val leadAllowance = ((effTargetVel - 0.22f) * 0.08f).coerceIn(0f, 0.025f)
        if (!fastChase && effectiveErr <= -leadAllowance) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // 2. Momentum braking: when closing rapidly onto target from below, release early so coast lands on target
        val closingVel = effPlayerVel - effTargetVel
        val brakeErr = if (fastChase) err else effectiveErr
        if (closingVel > 0.16f && brakeErr < closingVel * 0.25f) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // 3. Fast-falling target while nearly aligned: let gravity pull the bar down smoothly
        if (effTargetVel < -0.18f && effectiveErr < 0.025f) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // 4. Fast climb when genuinely behind target or chasing a fast-rising target:
        //    do NOT let inFlightCredit throttle climbing/chasing!
        val fastClimb3 = (err > 0.22f || (err > 0.12f && effTargetVel > 0.30f) || (err > 0.08f && effTargetVel > 0.55f)) &&
            closingVel < 0.55f
        val fastClimb2 = (err > 0.10f || fastChase) && closingVel < 0.42f
        if (fastClimb3 || fastClimb2) {
            val tapCount = if (fastClimb3) 3 else 2
            val burstPeriod = maxOf(basePeriod.coerceIn(26L, 34L), tapDurationMs + MIN_RELEASE_GAP_MS)
            val nextPause = (tapCount * burstPeriod).coerceAtLeast(30L)
            return TapDecision(
                shouldTap = true,
                tapCount = tapCount,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = burstPeriod,
                nextPauseMs = nextPause,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        // 5. Smart braking & hovering near/inside target: single paced tap with responsive nextPauseMs (30..125ms)
        val drive = HOVER_DRIVE + K_P * effectiveErr + K_V * effTargetVel - K_CLOSING * closingVel
        if (drive < MIN_TAP_DRIVE) {
            return TapDecision(
                shouldTap = false,
                tapCount = 0,
                tapDurationMs = tapDurationMs,
                tapPeriodMs = minTapPeriod,
                nextPauseMs = minPauseFallback,
                activeInMinigame = true,
                playerNorm = playerNorm,
                targetNorm = targetNorm,
                targetVelPerSec = targetVel,
                errorNorm = effectiveErr
            )
        }

        val fastPause = maxOf(30L, tapDurationMs + MIN_RELEASE_GAP_MS).toFloat()
        val hoverPause = 70f
        val slowPause = 125f
        val rawPause = if (drive >= HOVER_DRIVE) {
            val t = ((drive - HOVER_DRIVE) / 0.42f).coerceIn(0f, 1f)
            (hoverPause + t * (fastPause - hoverPause)).roundToLong()
        } else {
            val t = ((HOVER_DRIVE - drive) / (HOVER_DRIVE - MIN_TAP_DRIVE)).coerceIn(0f, 1f)
            (hoverPause + t * (slowPause - hoverPause)).roundToLong()
        }
        val nextPause = maxOf(tapDurationMs + MIN_RELEASE_GAP_MS, rawPause).coerceIn(30L, 125L)

        return TapDecision(
            shouldTap = true,
            tapCount = 1,
            tapDurationMs = tapDurationMs,
            tapPeriodMs = minTapPeriod,
            nextPauseMs = nextPause,
            activeInMinigame = true,
            playerNorm = playerNorm,
            targetNorm = targetNorm,
            targetVelPerSec = targetVel,
            errorNorm = effectiveErr
        )
    }

    fun markTapDispatched(nowMs: Long, decision: TapDecision) {
        decayInFlightCredit(nowMs)
        lastTapDispatchedMs = nowMs
        nextAllowedTapMs = nowMs + decision.nextPauseMs
        if (decision.shouldTap && decision.tapCount > 0) {
            inFlightCredit = (inFlightCredit + decision.tapCount * IMPULSE_PER_TAP)
                .coerceIn(0f, MAX_IN_FLIGHT_CREDIT)
        }
    }
}
