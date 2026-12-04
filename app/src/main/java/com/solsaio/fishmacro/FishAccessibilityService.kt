package com.solsaio.fishmacro

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

/**
 * Low-latency tap & rapid-reel gesture dispatcher via Android AccessibilityService.
 */
class FishAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: FishAccessibilityService? = null
            private set
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var rapidTapping = false
    private var tapX = 0f
    private var tapY = 0f
    private var tapIntervalMs = 65L

    private val rapidTapRunnable = object : Runnable {
        override fun run() {
            if (!rapidTapping) return
            // Slight ±4px jitter so touches feel natural and never stall
            val jx = tapX + Random.nextInt(-4, 5)
            val jy = tapY + Random.nextInt(-4, 5)
            val path = Path().apply { moveTo(jx, jy) }
            val stroke = GestureDescription.StrokeDescription(path, 0L, 22L)
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            dispatchGesture(gesture, null, null)
            mainHandler.postDelayed(this, tapIntervalMs)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Not needed
    }

    override fun onInterrupt() {
        stopRapidTap()
    }

    override fun onDestroy() {
        stopRapidTap()
        if (instance === this) instance = null
        super.onDestroy()
    }

    fun startRapidTap(x: Float, y: Float, intervalMs: Long = 65L) {
        mainHandler.post {
            tapX = x
            tapY = y
            tapIntervalMs = intervalMs.coerceIn(40L, 180L)
            if (!rapidTapping) {
                rapidTapping = true
                mainHandler.removeCallbacks(rapidTapRunnable)
                rapidTapRunnable.run()
            }
        }
    }

    fun stopRapidTap() {
        mainHandler.post {
            rapidTapping = false
            mainHandler.removeCallbacks(rapidTapRunnable)
        }
    }
}
