package com.solsaio.fishmacro

import android.graphics.Rect
import android.media.Image
import kotlin.math.max
import kotlin.math.min

/**
 * Calibrated directly against Sol's RNG fishing minigame:
 * - Solid cyan/teal reel bar (R~58..63, G~188..189, B~172..173) inside dark track
 * - Cleanly rejects "Bite!" banner (no solid horizontal cyan fill) and "Fish Caught!" popup
 * - Runs directly on ImageReader RGBA_8888 ByteBuffer (< 1.5ms/frame)
 */
class FishBarAnalyzer {

    data class FrameResult(
        val reelingActive: Boolean,
        val cyanFillFraction: Float, // 0..1 width of solid cyan bar
        val darkRatio: Float,
        val cannotFishRed: Boolean
    )

    fun analyze(image: Image, barPx: Rect): FrameResult {
        val plane = image.planes[0]
        val buf = plane.buffer
        val pixelStride = plane.pixelStride
        val rowStride = plane.rowStride

        val imgW = image.width
        val imgH = image.height
        val left = barPx.left.coerceIn(0, imgW - 2)
        val right = barPx.right.coerceIn(left + 2, imgW)
        val top = barPx.top.coerceIn(0, imgH - 2)
        val bottom = barPx.bottom.coerceIn(top + 2, imgH)

        val width = right - left
        val height = bottom - top

        val colCyanCount = IntArray(width)
        var darkPixels = 0
        var totalSampled = 0

        val yStep = if (height > 14) 2 else 1
        var y = top
        while (y < bottom) {
            val rowBase = y * rowStride
            var x = 0
            while (x < width) {
                val offset = rowBase + (left + x) * pixelStride
                val r = buf.get(offset).toInt() and 0xFF
                val g = buf.get(offset + 1).toInt() and 0xFF
                val b = buf.get(offset + 2).toInt() and 0xFF
                val maxC = max(r, max(g, b))

                if (maxC < 70) darkPixels++

                // Sol's RNG cyan/teal reel bar signature (median RGB ~ 60, 188, 173)
                if (g > 130 && b > 120 && (g - r) > 55 && (b - r) > 45) {
                    colCyanCount[x]++
                }
                totalSampled++
                x++
            }
            y += yStep
        }

        val rowsSampled = max(1, (height + yStep - 1) / yStep)
        val darkRatio = darkPixels.toFloat() / max(1, totalSampled)

        // Longest continuous solid cyan run (columns with >= 38% cyan vertical fill)
        // Rejects "Bite!" text (which has fragmented thin strokes, run length ~ 0)
        val cyanColThresh = max(2, (rowsSampled * 0.38f).toInt())
        var bestRunLen = 0
        var curLen = 0
        for (x in 0 until width) {
            if (colCyanCount[x] >= cyanColThresh) {
                curLen++
                if (curLen > bestRunLen) bestRunLen = curLen
            } else {
                curLen = 0
            }
        }

        val cyanFrac = bestRunLen.toFloat() / max(1, width)

        // Active reeling requires BOTH dark track backdrop AND a solid cyan bar (>= 14% of bar width)
        val reelingActive = darkRatio >= 0.20f && cyanFrac >= 0.14f

        val redWarn = if (!reelingActive) {
            checkRedWarning(buf, pixelStride, rowStride, imgW, imgH)
        } else {
            false
        }

        return FrameResult(reelingActive, cyanFrac, darkRatio, redWarn)
    }

    private fun checkRedWarning(
        buf: java.nio.ByteBuffer,
        pixelStride: Int,
        rowStride: Int,
        imgW: Int,
        imgH: Int
    ): Boolean {
        val x0 = (imgW * 0.35f).toInt()
        val x1 = (imgW * 0.65f).toInt()
        val y0 = (imgH * 0.12f).toInt()
        val y1 = (imgH * 0.28f).toInt()
        var redCount = 0
        var total = 0
        var y = y0
        while (y < y1) {
            val rowBase = y * rowStride
            var x = x0
            while (x < x1) {
                val off = rowBase + x * pixelStride
                val r = buf.get(off).toInt() and 0xFF
                val g = buf.get(off + 1).toInt() and 0xFF
                val b = buf.get(off + 2).toInt() and 0xFF
                val minC = min(g, b)
                if (r > 205 && g < 80 && b < 80 && (r - minC) > 130) redCount++
                total++
                x += 4
            }
            y += 4
        }
        return total > 0 && (redCount.toFloat() / total) > 0.022f
    }
}
