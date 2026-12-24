package com.fishbot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class BotAccessibilityService : AccessibilityService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    @Volatile private var busySinceMs = 0L
    @Volatile private var activeBusyTimeoutMs = 240L
    @Volatile private var activeGestureId = 0L
    @Volatile private var lastTapReleaseMs = 0L
    @Volatile private var pendingTapRunnable: Runnable? = null
    private val gestureSeq = AtomicLong(0L)

    override fun onServiceConnected() {
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {
        cancelPendingTaps()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        cancelPendingTaps()
        instance = null
        return super.onUnbind(intent)
    }

    /**
     * Immediately cancels any queued chained taps so no extra taps fire after the controller
     * stops tapping or exits the fishing minigame.
     */
    fun cancelPendingTaps() {
        activeGestureId = gestureSeq.incrementAndGet()
        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null
        busy = false
    }

    /**
     * Discrete single-pointer tap-and-release at a fixed screen point (x, y) — NO dragging,
     * NO sustained holds, and NEVER multiple strokes in one GestureDescription!
     *
     * Android's MotionEventInjector assigns distinct multi-touch pointer IDs (0, 1, 2) when
     * multiple StrokeDescriptions are packed into one GestureDescription, causing OEM ROMs and
     * Roblox Mobile to drop or mishandle taps. Instead, each tap is dispatched as a single
     * pointer-0 stroke of 18..24ms (default 20ms, clamped 16..26ms — strictly discrete, NEVER
     * a sustained hold), and any remaining taps when count > 1 are chained sequentially via
     * mainHandler after onCompleted + releaseGapMs (>= 10ms).
     */
    fun tapBurst(
        x: Float,
        y: Float,
        count: Int = 1,
        periodMs: Long = 30L,
        tapDurationMs: Long = (periodMs.coerceIn(26L, 120L) * 2L / 3L).coerceIn(18L, 24L)
    ): Boolean {
        if (count <= 0) return false
        val n = count.coerceIn(1, 4)
        val period = periodMs.coerceIn(26L, 120L)
        val tapDur = tapDurationMs.coerceIn(MIN_TAP_DURATION_MS, MAX_TAP_DURATION_MS)
        val releaseGapMs = (period - tapDur).coerceAtLeast(MIN_RELEASE_GAP_MS)

        val now = SystemClock.elapsedRealtime()
        if (busy && now - busySinceMs < activeBusyTimeoutMs) return false
        if (lastTapReleaseMs > 0L && now >= lastTapReleaseMs && now - lastTapReleaseMs < MIN_RELEASE_GAP_MS) {
            return false
        }

        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null

        val gestureId = gestureSeq.incrementAndGet()
        activeGestureId = gestureId
        busy = true
        busySinceMs = now
        activeBusyTimeoutMs = (tapDur + 240L).coerceIn(240L, 650L)

        return dispatchSingleChainedTap(
            x = x,
            y = y,
            tapIndex = 0,
            remainingAfterThis = n - 1,
            tapDur = tapDur,
            releaseGapMs = releaseGapMs,
            gestureId = gestureId
        )
    }

    private fun dispatchSingleChainedTap(
        x: Float,
        y: Float,
        tapIndex: Int,
        remainingAfterThis: Int,
        tapDur: Long,
        releaseGapMs: Long,
        gestureId: Long
    ): Boolean {
        if (activeGestureId != gestureId) return false

        val now = SystemClock.elapsedRealtime()
        busySinceMs = now
        activeBusyTimeoutMs = (tapDur + 240L).coerceIn(240L, 650L)

        // 1px micro-offset prevents OEM touch drivers from coalescing consecutive taps
        val jx = (x + (tapIndex % 3 - 1)).coerceAtLeast(1f)
        val jy = y.coerceAtLeast(1f)
        val path = Path().apply { moveTo(jx, jy) }
        val stroke = GestureDescription.StrokeDescription(path, 0L, tapDur)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()

        val ok = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) {
                val completedAt = SystemClock.elapsedRealtime()
                lastTapReleaseMs = completedAt
                if (activeGestureId != gestureId) return
                if (remainingAfterThis <= 0) {
                    pendingTapRunnable = null
                    busy = false
                } else {
                    busySinceMs = completedAt
                    activeBusyTimeoutMs = (releaseGapMs + tapDur + 240L).coerceIn(240L, 700L)
                    val nextTask = Runnable {
                        if (activeGestureId != gestureId) return@Runnable
                        pendingTapRunnable = null
                        dispatchSingleChainedTap(
                            x = x,
                            y = y,
                            tapIndex = tapIndex + 1,
                            remainingAfterThis = remainingAfterThis - 1,
                            tapDur = tapDur,
                            releaseGapMs = releaseGapMs,
                            gestureId = gestureId
                        )
                    }
                    pendingTapRunnable = nextTask
                    mainHandler.postDelayed(nextTask, releaseGapMs)
                }
            }

            override fun onCancelled(d: GestureDescription?) {
                lastTapReleaseMs = SystemClock.elapsedRealtime()
                if (activeGestureId == gestureId) {
                    pendingTapRunnable = null
                    busy = false
                }
            }
        }, mainHandler)

        if (!ok) {
            if (activeGestureId == gestureId) {
                pendingTapRunnable = null
                busy = false
            }
            return false
        }
        return true
    }

    /** Fast non-blocking single discrete tap. */
    fun tap(x: Float, y: Float, durationMs: Long = DEFAULT_TAP_DURATION_MS) {
        val dur = durationMs.coerceIn(MIN_TAP_DURATION_MS, MAX_TAP_DURATION_MS)
        tapBurst(
            x = x,
            y = y,
            count = 1,
            periodMs = (dur + MIN_RELEASE_GAP_MS).coerceIn(26L, 120L),
            tapDurationMs = dur
        )
    }

    /** Blocking tap/hold used for sequential cast, sell, and reset actions. */
    fun tapBlocking(x: Float, y: Float, durationMs: Long = 100L): Boolean {
        cancelPendingTaps()
        val dur = durationMs.coerceIn(30L, 5000L)
        val latch = CountDownLatch(1)
        var result = false
        val path = Path().apply { moveTo(x, y) }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, dur))
            .build()
        val dispatched = dispatchGesture(g, object : GestureResultCallback() {
            override fun onCompleted(d: GestureDescription?) {
                result = true
                latch.countDown()
            }
            override fun onCancelled(d: GestureDescription?) {
                result = false
                latch.countDown()
            }
        }, null)
        if (!dispatched) return false
        latch.await(dur + 2000L, TimeUnit.MILLISECONDS)
        return result
    }

    /**
     * Moves the virtual joystick from (centerX, centerY) to (targetX, targetY) and holds for holdMs.
     *
     * When withJump=true: uses a SINGLE multi-touch GestureDescription (NO continueStroke!)
     * so Android 12-15 Samsung One UI never cancels the 2-finger Jump+Move gesture!
     * Stroke 1 slides quickly to targetX,targetY and oscillates 2px around target so ~92% of the
     * duration stays at full joystick deflection, while Stroke 2 simultaneously holds the Jump button.
     */
    fun joystickHold(
        centerX: Float,
        centerY: Float,
        targetX: Float,
        targetY: Float,
        holdMs: Long,
        withJump: Boolean = false,
        jumpX: Float = 0f,
        jumpY: Float = 0f,
        jumpHoldMs: Long = 0L
    ): Boolean {
        cancelPendingTaps()
        val dur = holdMs.coerceIn(80L, 55000L)

        if (withJump && jumpHoldMs > 0L) {
            // Build single-gesture multi-touch: Joystick path + Jump hold simultaneously
            val joyPath = Path().apply {
                moveTo(centerX, centerY)
                lineTo(targetX, targetY)
                // Add micro-segments around (targetX, targetY) so >92% of arc length is at full deflection
                val loops = (dur / 40L).toInt().coerceIn(8, 250)
                for (i in 0 until loops) {
                    val ox = if (i % 2 == 0) 2f else -2f
                    lineTo(targetX + ox, targetY)
                }
            }
            val joyStroke = GestureDescription.StrokeDescription(joyPath, 0, dur)

            val jStart = 50L.coerceAtMost(dur / 4L)
            val jDur = jumpHoldMs.coerceIn(80L, (dur - jStart).coerceAtLeast(80L))
            val jumpPath = Path().apply { moveTo(jumpX, jumpY) }
            val jumpStroke = GestureDescription.StrokeDescription(jumpPath, jStart, jDur)

            val gesture = GestureDescription.Builder()
                .addStroke(joyStroke)
                .addStroke(jumpStroke)
                .build()

            val latch = CountDownLatch(1)
            var ok = false
            if (!dispatchGesture(gesture, object : GestureResultCallback() {
                    override fun onCompleted(d: GestureDescription?) { ok = true; latch.countDown() }
                    override fun onCancelled(d: GestureDescription?) { ok = false; latch.countDown() }
                }, null)) {
                return false
            }
            latch.await(dur + 2000L, TimeUnit.MILLISECONDS)
            return ok
        }

        // Standard 1-finger joystick slide + hold (2 continued strokes)
        val slideMs = 65L
        val slidePath = Path().apply {
            moveTo(centerX, centerY)
            lineTo(targetX, targetY)
        }
        val stroke1 = GestureDescription.StrokeDescription(slidePath, 0, slideMs, true)
        val gesture1 = GestureDescription.Builder().addStroke(stroke1).build()

        val latch1 = CountDownLatch(1)
        var ok1 = false
        if (!dispatchGesture(gesture1, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok1 = true; latch1.countDown() }
                override fun onCancelled(d: GestureDescription?) { ok1 = false; latch1.countDown() }
            }, null)) {
            return false
        }
        latch1.await(1500L, TimeUnit.MILLISECONDS)
        if (!ok1) return false

        val holdPath = Path().apply { moveTo(targetX, targetY) }
        val stroke2 = stroke1.continueStroke(holdPath, 0, dur, false)
        val gesture2 = GestureDescription.Builder().addStroke(stroke2).build()

        val latch2 = CountDownLatch(1)
        var ok2 = false
        if (!dispatchGesture(gesture2, object : GestureResultCallback() {
                override fun onCompleted(d: GestureDescription?) { ok2 = true; latch2.countDown() }
                override fun onCancelled(d: GestureDescription?) { ok2 = false; latch2.countDown() }
            }, null)) {
            return false
        }
        latch2.await(dur + 2000L, TimeUnit.MILLISECONDS)
        return ok2
    }

    companion object {
        private const val DEFAULT_TAP_DURATION_MS = 20L
        private const val MIN_TAP_DURATION_MS = 16L
        private const val MAX_TAP_DURATION_MS = 26L
        private const val MIN_RELEASE_GAP_MS = 10L

        @Volatile var instance: BotAccessibilityService? = null
    }
}
