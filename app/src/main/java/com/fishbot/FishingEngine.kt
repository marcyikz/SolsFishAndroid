package com.fishbot

import java.nio.ByteBuffer
import kotlin.math.abs

enum class StartBtnState { NONE, BLUE_FISH, RED_EXIT }
enum class ResultPopup { NONE, CAUGHT, FAILED }

data class MinigameScan(
    val playerX: Int,
    val targetLeft: Int,
    val targetRight: Int,
    val trackLeft: Int,
    val trackRight: Int,
    val targetOccludedLeft: Boolean = false,
    val hasDarkTrack: Boolean = true
) {
    val hasPlayer: Boolean get() = playerX >= 0
    val hasTarget: Boolean get() = targetLeft >= 0 && targetRight > targetLeft
    val targetCenter: Float get() = (targetLeft + targetRight) / 2f
    val targetHalf: Float get() = ((targetRight - targetLeft) / 2f).coerceAtLeast(8f)
    val playerPct: Int get() = if (!hasPlayer) -1 else (((playerX - trackLeft) * 100f) / (trackRight - trackLeft).coerceAtLeast(1)).toInt().coerceIn(0, 100)
    val targetPct: Int get() = if (!hasTarget) -1 else (((targetCenter - trackLeft) * 100f) / (trackRight - trackLeft).coerceAtLeast(1)).toInt().coerceIn(0, 100)
}

/**
 * Pure vision analysis module for Sol's RNG mobile UI (all normalized 0..1 coordinates).
 */
object FishingEngine {

    /** Reference landscape aspect ratio (1024x472) where default UI coordinates were measured. */
    private const val REF_ASPECT = 1024f / 472f // 2.1695f
    private const val REF_START_X = 0.405f
    private const val REF_START_Y = 0.749f
    private const val REF_POPUP_CLOSE_X = 0.637f
    private const val REF_POPUP_CLOSE_Y = 0.114f
    private const val REF_SELL_CONFIRM_X = 0.423f
    private const val REF_SELL_CONFIRM_Y = 0.585f
    private const val REF_TRACK_X1 = 0.340f
    private const val REF_TRACK_X2 = 0.680f

    private val POPUP_NOTCH_SHIFTS = floatArrayOf(0f, -0.018f, 0.018f, -0.035f, 0.035f)
    private val START_NOTCH_SHIFTS = floatArrayOf(0f, -0.020f, 0.020f, -0.040f, 0.040f)

    private interface PixelSource {
        fun rgb(x: Int, y: Int): Int
    }

    private fun aspectScaleX(w: Int, h: Int): Float {
        val aspect = w.toFloat() / h.coerceAtLeast(1).toFloat()
        return (REF_ASPECT / aspect.coerceAtLeast(0.5f)).coerceIn(0.75f, 1.55f)
    }

    /**
     * Detects "Fish Caught!" or "Fishing Failed" centered dark modal popup.
     * Supports configured popup coordinates as well as aspect-ratio-scaled and notch-shifted
     * modal layouts across 16:9, 18:9, 20:9, and 21:9 screens with 0 false positives.
     */
    fun detectResultPopup(buf: ByteBuffer, rowStride: Int, ps: Int, w: Int, h: Int): ResultPopup {
        if (w < 32 || h < 32) return ResultPopup.NONE

        // 1. Primary check at configured popup close position and default centered modal bounds
        val primary = evaluateResultPopupWindow(
            buf = buf,
            rowStride = rowStride,
            ps = ps,
            w = w,
            h = h,
            closeX = Config.popupCloseX,
            closeY = Config.popupCloseY,
            closeHalfW = 0.018f,
            darkX1Norm = 0.380f,
            darkX2Norm = 0.620f,
            titleX1Norm = 0.380f,
            titleX2Norm = 0.610f,
            requireDarkCloseBackdrop = false
        )
        if (primary != ResultPopup.NONE) return primary

        // 2. Multi-phone aspect-ratio-scaled + notch-tolerant fallback around centered modal
        val scaleX = aspectScaleX(w, h)
        val closeHalfW = (0.018f * scaleX).coerceIn(0.015f, 0.028f)
        val candidateYs = if (abs(Config.popupCloseY - REF_POPUP_CLOSE_Y) > 0.015f) {
            floatArrayOf(REF_POPUP_CLOSE_Y, Config.popupCloseY)
        } else {
            floatArrayOf(REF_POPUP_CLOSE_Y)
        }

        for (cy in candidateYs) {
            for (notchShift in POPUP_NOTCH_SHIFTS) {
                val modalCenter = 0.500f + notchShift
                val candCloseX = modalCenter + (REF_POPUP_CLOSE_X - 0.500f) * scaleX
                val darkX1 = modalCenter + (0.380f - 0.500f) * scaleX
                val darkX2 = modalCenter + (0.620f - 0.500f) * scaleX
                val titleX1 = darkX1
                val titleX2 = modalCenter + (0.610f - 0.500f) * scaleX
                val res = evaluateResultPopupWindow(
                    buf = buf,
                    rowStride = rowStride,
                    ps = ps,
                    w = w,
                    h = h,
                    closeX = candCloseX,
                    closeY = cy,
                    closeHalfW = closeHalfW,
                    darkX1Norm = darkX1,
                    darkX2Norm = darkX2,
                    titleX1Norm = titleX1,
                    titleX2Norm = titleX2,
                    requireDarkCloseBackdrop = true
                )
                if (res != ResultPopup.NONE) return res
            }
        }
        return ResultPopup.NONE
    }

    private fun evaluateResultPopupWindow(
        buf: ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        closeX: Float,
        closeY: Float,
        closeHalfW: Float,
        darkX1Norm: Float,
        darkX2Norm: Float,
        titleX1Norm: Float,
        titleX2Norm: Float,
        requireDarkCloseBackdrop: Boolean
    ): ResultPopup {
        if (closeX < 0.05f || closeX > 0.95f || closeY < 0.03f || closeY > 0.40f) {
            return ResultPopup.NONE
        }
        val cx1 = ((closeX - closeHalfW) * w).toInt().coerceIn(0, w - 1)
        val cx2 = ((closeX + closeHalfW) * w).toInt().coerceIn(0, w - 1)
        val cy1 = ((closeY - 0.024f) * h).toInt().coerceIn(0, h - 1)
        val cy2 = ((closeY + 0.024f) * h).toInt().coerceIn(0, h - 1)
        if (cx2 <= cx1 || cy2 <= cy1) return ResultPopup.NONE

        var xWhite = 0
        var xDark = 0
        var closeArea = 0
        for (y in cy1..cy2) {
            val rowOff = y * rowStride
            for (x in cx1..cx2) {
                val o = rowOff + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (r > 150 && g > 150 && b > 150) xWhite++
                if (r < 45 && g < 45 && b < 45) xDark++
                closeArea++
            }
        }
        val minWhite = (closeArea * 12 / 912).coerceIn(10, 48)
        if (xWhite < minWhite) return ResultPopup.NONE
        if (requireDarkCloseBackdrop) {
            // Reject solid light overlay buttons or bright sky; 'X' is thin white strokes on dark modal corner
            if (xWhite * 100 > closeArea * 40 || xDark * 100 < closeArea * 55) {
                return ResultPopup.NONE
            }
        }

        val darkY = (0.22f * h).toInt().coerceIn(0, h - 1)
        val darkRowOff = darkY * rowStride
        val dx1 = (darkX1Norm * w).toInt().coerceIn(0, w - 5)
        val dx2 = (darkX2Norm * w).toInt().coerceIn(dx1 + 4, w - 1)
        var darkCnt = 0
        var totalDark = 0
        val stepX = ((dx2 - dx1) / 30).coerceAtLeast(2)
        var x = dx1
        while (x <= dx2) {
            val o = darkRowOff + x * ps
            val r = buf.get(o).toInt() and 0xFF
            val g = buf.get(o + 1).toInt() and 0xFF
            val b = buf.get(o + 2).toInt() and 0xFF
            if (r < 36 && g < 36 && b < 36) darkCnt++
            totalDark++
            x += stepX
        }
        if (totalDark == 0 || darkCnt * 100 / totalDark < 80) return ResultPopup.NONE

        val ty1 = (0.11f * h).toInt().coerceIn(0, h - 5)
        val ty2 = (0.18f * h).toInt().coerceIn(ty1 + 4, h - 1)
        val tx1 = (titleX1Norm * w).toInt().coerceIn(0, w - 5)
        val tx2 = (titleX2Norm * w).toInt().coerceIn(tx1 + 4, w - 1)
        var titleW = 0
        var titleR = 0
        var titleSamples = 0
        for (ry in ty1..ty2 step 2) {
            val rowOff = ry * rowStride
            for (rx in tx1..tx2 step 2) {
                val o = rowOff + rx * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (r > 180 && g > 180 && b > 180) titleW++
                else if (r > 160 && g < 85 && b < 85) titleR++
                titleSamples++
            }
        }
        val minTitleHits = ((titleSamples * 70) / 2006).coerceIn(30, 140)
        return when {
            titleR >= minTitleHits && titleR > titleW -> ResultPopup.FAILED
            titleW >= minTitleHits -> ResultPopup.CAUGHT
            else -> ResultPopup.NONE
        }
    }

    /**
     * Detects Blue "Fish" button vs Red "Exit" button.
     * First checks configured (Config.startX, Config.startY), then falls back to an
     * aspect-ratio-adapted + notch-tolerant window gated by surrounding dark dialog background
     * so open gameplay water/terrain never triggers false positives.
     */
    fun detectStartButton(buf: ByteBuffer, rowStride: Int, ps: Int, w: Int, h: Int): StartBtnState {
        if (w < 32 || h < 32) return StartBtnState.NONE

        // 1. Primary check at configured button position
        val primary = scanStartButtonBox(
            buf = buf,
            rowStride = rowStride,
            ps = ps,
            w = w,
            h = h,
            centerX = Config.startX,
            centerY = Config.startY,
            halfW = 0.065f,
            halfH = 0.026f,
            // Bright open ocean / sky / grass filling the button box is never a dark-dialog Fish/Exit button
            rejectBrightTerrain = true
        )
        if (primary != StartBtnState.NONE) return primary

        // 2. Aspect-ratio-adapted fallback for centered Roblox "Fishing" dialog across different phones/notches
        val scaleX = aspectScaleX(w, h)
        val halfW = (0.065f * scaleX).coerceIn(0.050f, 0.095f)
        val candidateYs = if (abs(Config.startY - REF_START_Y) > 0.015f) {
            floatArrayOf(REF_START_Y, Config.startY)
        } else {
            floatArrayOf(REF_START_Y)
        }

        for (cy in candidateYs) {
            for (notchShift in START_NOTCH_SHIFTS) {
                val dialogCenter = 0.500f + notchShift
                val candStartX = dialogCenter + (REF_START_X - 0.500f) * scaleX
                if (!hasDarkFishingDialogBackdrop(buf, rowStride, ps, w, h, dialogCenter, candStartX, cy, scaleX)) {
                    continue
                }
                val state = scanStartButtonBox(
                    buf = buf,
                    rowStride = rowStride,
                    ps = ps,
                    w = w,
                    h = h,
                    centerX = candStartX,
                    centerY = cy,
                    halfW = halfW,
                    halfH = 0.026f,
                    rejectBrightTerrain = true
                )
                if (state != StartBtnState.NONE) return state
            }
        }
        return StartBtnState.NONE
    }

    private fun scanStartButtonBox(
        buf: ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        centerX: Float,
        centerY: Float,
        halfW: Float,
        halfH: Float,
        rejectBrightTerrain: Boolean
    ): StartBtnState {
        val x1 = ((centerX - halfW) * w).toInt().coerceIn(0, w - 1)
        val x2 = ((centerX + halfW) * w).toInt().coerceIn(0, w - 1)
        val y1 = ((centerY - halfH) * h).toInt().coerceIn(0, h - 1)
        val y2 = ((centerY + halfH) * h).toInt().coerceIn(0, h - 1)
        if (x2 - x1 < 8 || y2 - y1 < 4) return StartBtnState.NONE

        var blueCnt = 0
        var redCnt = 0
        var brightOceanOrGrassCnt = 0
        var samples = 0
        for (y in y1..y2 step 4) {
            val rowOff = y * rowStride
            for (x in x1..x2 step 4) {
                val o = rowOff + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (rejectBrightTerrain && g > 130 && (b > 170 || g > r + 40)) {
                    brightOceanOrGrassCnt++
                }
                val isTrueBlue = b > r + 25 && b > g + 10 && b > 65
                // True crimson red: r dominates both g and b, and g does not sit far above b like tan/brown/orange sand
                val isTrueCrimson = r > g + 25 && r > b + 25 && r > 65 && g <= b + 20 && (r - g) > (g - b) + 12
                if (isTrueBlue) blueCnt++
                else if (isTrueCrimson) redCnt++
                samples++
            }
        }
        if (samples == 0) return StartBtnState.NONE
        if (rejectBrightTerrain && brightOceanOrGrassCnt * 100 >= samples * 30) {
            return StartBtnState.NONE
        }
        val minHits = ((samples * 8) / 238).coerceAtLeast(8)
        return when {
            blueCnt >= minHits && blueCnt > redCnt * 2 -> StartBtnState.BLUE_FISH
            redCnt >= minHits && redCnt > blueCnt * 2 -> StartBtnState.RED_EXIT
            else -> StartBtnState.NONE
        }
    }

    /**
     * Verifies dark translucent Fishing dialog interior both to the right of the Fish/Exit button
     * and directly above the button so open ocean, sky, grass, or sand never trigger false positives.
     */
    private fun hasDarkFishingDialogBackdrop(
        buf: ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        dialogCenter: Float,
        btnCenterX: Float,
        btnCenterY: Float,
        scaleX: Float
    ): Boolean {
        // Region 1: Empty dark dialog interior to the right of the button
        val rx1 = ((dialogCenter + 0.025f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val rx2 = ((dialogCenter + 0.155f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val ry1 = ((btnCenterY - 0.032f) * h).toInt().coerceIn(0, h - 1)
        val ry2 = ((btnCenterY + 0.024f) * h).toInt().coerceIn(0, h - 1)
        if (rx2 - rx1 < 8 || ry2 - ry1 < 4) return false

        val rStepX = ((rx2 - rx1) / 10).coerceAtLeast(2)
        val rStepY = ((ry2 - ry1) / 4).coerceAtLeast(2)
        var rightDark = 0
        var rightTotal = 0
        var y = ry1
        while (y <= ry2) {
            val rowOff = y * rowStride
            var x = rx1
            while (x <= rx2) {
                val o = rowOff + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (r < 68 && g < 82 && b < 98) rightDark++
                rightTotal++
                x += rStepX
            }
            y += rStepY
        }
        if (rightTotal == 0 || rightDark * 100 < rightTotal * 80) return false

        // Region 2: Dark dialog band between subtitle text and button top edge
        val ax1 = ((btnCenterX - 0.055f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val ax2 = ((dialogCenter + 0.120f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val ay = ((btnCenterY - 0.056f) * h).toInt().coerceIn(0, h - 1)
        if (ax2 - ax1 < 8) return false
        val aStepX = ((ax2 - ax1) / 12).coerceAtLeast(2)
        val aRowOff = ay * rowStride
        var aboveDark = 0
        var aboveTotal = 0
        var ax = ax1
        while (ax <= ax2) {
            val o = aRowOff + ax * ps
            val r = buf.get(o).toInt() and 0xFF
            val g = buf.get(o + 1).toInt() and 0xFF
            val b = buf.get(o + 2).toInt() and 0xFF
            if (r < 92 && g < 92 && b < 96) aboveDark++
            aboveTotal++
            ax += aStepX
        }
        return aboveTotal > 0 && aboveDark * 100 >= aboveTotal * 78
    }

    /**
     * Checks whether Captain Flarg's dialog is actually open (blue "[ Sell Fish ]" button
     * at (0.500, 0.873), instead of the white-bordered "Roll" button!) so we NEVER tap Roll!
     */
    fun isCaptainFlargDialogOpen(buf: ByteBuffer, rowStride: Int, ps: Int, w: Int, h: Int): Boolean {
        val x1 = ((Config.sellDialogX - 0.065f) * w).toInt().coerceIn(0, w - 1)
        val x2 = ((Config.sellDialogX + 0.065f) * w).toInt().coerceIn(0, w - 1)
        val y1 = ((Config.sellDialogY - 0.028f) * h).toInt().coerceIn(0, h - 1)
        val y2 = ((Config.sellDialogY + 0.028f) * h).toInt().coerceIn(0, h - 1)
        var bluePx = 0
        for (y in y1..y2 step 2) {
            val rowOff = y * rowStride
            for (x in x1..x2 step 2) {
                val o = rowOff + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (b > r + 40 && b > 120) bluePx++
            }
        }
        return bluePx >= 25
    }

    /**
     * Detects the green "Sell" confirm button inside the centered dark "Sell Confirm" modal
     * around `(Config.sellConfirmX, Config.sellConfirmY)`, with aspect-ratio & notch-shift
     * fallback gated by dark modal interior pixels above the button so open gameplay grass
     * and an empty Fishing Shop return false.
     */
    fun isSellConfirmDialogOpen(buf: ByteBuffer, rowStride: Int, ps: Int, w: Int, h: Int): Boolean {
        if (w < 32 || h < 32) return false
        val scaleX = aspectScaleX(w, h)
        val halfW = (0.055f * scaleX).coerceIn(0.042f, 0.082f)

        if (matchSellConfirmAt(buf, rowStride, ps, w, h, Config.sellConfirmX, Config.sellConfirmY, halfW, scaleX)) {
            return true
        }

        val candidateYs = if (abs(Config.sellConfirmY - REF_SELL_CONFIRM_Y) > 0.015f) {
            floatArrayOf(REF_SELL_CONFIRM_Y, Config.sellConfirmY)
        } else {
            floatArrayOf(REF_SELL_CONFIRM_Y)
        }
        for (cy in candidateYs) {
            for (notchShift in POPUP_NOTCH_SHIFTS) {
                val candX = 0.500f + notchShift + (REF_SELL_CONFIRM_X - 0.500f) * scaleX
                if (matchSellConfirmAt(buf, rowStride, ps, w, h, candX, cy, halfW, scaleX)) {
                    return true
                }
            }
        }
        return false
    }

    private fun matchSellConfirmAt(
        buf: ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        btnX: Float,
        btnY: Float,
        halfW: Float,
        scaleX: Float
    ): Boolean {
        if (btnX < 0.08f || btnX > 0.92f || btnY < 0.15f || btnY > 0.90f) return false

        val x1 = ((btnX - halfW) * w).toInt().coerceIn(0, w - 1)
        val x2 = ((btnX + halfW) * w).toInt().coerceIn(0, w - 1)
        val y1 = ((btnY - 0.028f) * h).toInt().coerceIn(0, h - 1)
        val y2 = ((btnY + 0.028f) * h).toInt().coerceIn(0, h - 1)
        if (x2 - x1 < 6 || y2 - y1 < 4) return false

        val stepX = ((x2 - x1) / 24).coerceAtLeast(2)
        val stepY = ((y2 - y1) / 10).coerceAtLeast(2)
        var greenPx = 0
        var samples = 0
        var y = y1
        while (y <= y2) {
            val rowOff = y * rowStride
            var x = x1
            while (x <= x2) {
                val o = rowOff + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (g > 120 && g > r + 30 && g > b + 30) greenPx++
                samples++
                x += stepX
            }
            y += stepY
        }
        if (samples == 0 || greenPx < 10 || greenPx * 100 < samples * 10) return false

        // Require dark modal backdrop directly above the green button (rejects grass/terrain)
        val ax1 = ((btnX - 0.045f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val ax2 = ((btnX + 0.135f * scaleX) * w).toInt().coerceIn(0, w - 1)
        val ay1 = ((btnY - 0.100f) * h).toInt().coerceIn(0, h - 1)
        val ay2 = ((btnY - 0.048f) * h).toInt().coerceIn(0, h - 1)
        if (ax2 - ax1 < 8 || ay2 - ay1 < 4) return false

        val aStepX = ((ax2 - ax1) / 16).coerceAtLeast(2)
        val aStepY = ((ay2 - ay1) / 6).coerceAtLeast(2)
        var darkAbove = 0
        var greenAbove = 0
        var totalAbove = 0
        var ay = ay1
        while (ay <= ay2) {
            val rowOff = ay * rowStride
            var ax = ax1
            while (ax <= ax2) {
                val o = rowOff + ax * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                if (r < 68 && g < 72 && b < 84) darkAbove++
                if (g > 120 && g > r + 30 && g > b + 30) greenAbove++
                totalAbove++
                ax += aStepX
            }
            ay += aStepY
        }
        return totalAbove > 0 && darkAbove * 100 >= totalAbove * 58 && greenAbove * 100 <= totalAbove * 12
    }

    /**
     * Matches Sol's RNG pure cyan/teal player bar across ALL biomes while excluding
     * cyan-over-purple `(107,110,213)` / `(88,133,198)`, cyan-over-blue, and cyan-over-green blends.
     */
    private fun isCyanFill(r: Int, g: Int, b: Int): Boolean =
        r < 76 && g in 100..208 && b in 120..215 && (g - r) >= 68 && (b - r) >= 75 && (b - g) in -20..42

    /** Finds the white diamond pointer (▼) floating directly above the horizontal fishing track. */
    private fun findWhitePointerX(
        src: PixelSource, w: Int, h: Int, l: Int, r: Int, ty: Int
    ): Int {
        val py1 = (ty - (0.075f * h).toInt()).coerceIn(0, h - 1)
        val py2 = (ty - (0.022f * h).toInt()).coerceIn(0, h - 1)
        if (py2 <= py1) return -1

        // Extend scan +/-3% beyond [l..r] so the white diamond at 0% left wall or 100% right wall is ALWAYS seen!
        val pad = (w * 0.03f).toInt().coerceAtLeast(10)
        val scanL = (l - pad).coerceAtLeast(2)
        val scanR = (r + pad).coerceAtMost(w - 3)

        var bestCenter = -1
        var bestScore = 0
        var curStart = -1
        var curScore = 0
        val maxClusterWidth = (w * 0.045f).toInt().coerceAtLeast(18)

        for (x in scanL..scanR step 2) {
            var hits = 0
            for (y in py1..py2 step 2) {
                val rgb = src.rgb(x, y)
                val pr = (rgb ushr 16) and 0xFF
                val pg = (rgb ushr 8) and 0xFF
                val pb = rgb and 0xFF
                val mx = maxOf(pr, pg, pb)
                val mn = minOf(pr, pg, pb)
                if (mn > 160 && (mx - mn) < 48) hits++
            }
            if (hits >= 2) {
                if (curStart == -1) { curStart = x; curScore = hits } else curScore += hits
                if ((x - curStart) <= maxClusterWidth && curScore > bestScore) {
                    bestScore = curScore
                    bestCenter = (curStart + x) / 2
                }
            } else {
                curStart = -1
                curScore = 0
            }
        }
        return bestCenter
    }

    private data class BandEval(
        val score: Int,
        val activeCols: Int,
        val borderRows: Int
    )

    /**
     * Automatically refines the vertical bar center around [nominalTy] within
     * `nominalTy - 0.040f * h .. nominalTy + 0.030f * h` (strictly above the bottom thin
     * progress bar which sits ~0.075f * h below the upper bar) so minor trackY offsets across
     * phones never miss the thick upper fishing bar interior.
     */
    private fun refineTrackCenterY(
        src: PixelSource,
        h: Int,
        l: Int,
        r: Int,
        nominalTy: Int,
        halfBand: Int,
        sampledRows: Int,
        lastDy: Int,
        minColoredRows: Int
    ): Int {
        val minCy = (nominalTy - (0.040f * h).toInt()).coerceAtLeast(halfBand + 2)
        val maxCy = (nominalTy + (0.030f * h).toInt()).coerceAtMost(h - halfBand - 3)
        if (maxCy <= minCy) return nominalTy

        val yStep = (h * 0.004f).toInt().coerceIn(2, 4)
        val rowGrayHits = IntArray(sampledRows)

        val nominalEval = evaluateCandidateBandY(
            src, h, l, r, nominalTy, nominalTy, yStep,
            halfBand, sampledRows, lastDy, minColoredRows, rowGrayHits
        )

        var bestCy = nominalTy
        var bestEval = nominalEval

        var cy = minCy
        while (cy <= maxCy) {
            if (cy != nominalTy) {
                val ev = evaluateCandidateBandY(
                    src, h, l, r, cy, nominalTy, yStep,
                    halfBand, sampledRows, lastDy, minColoredRows, rowGrayHits
                )
                if (ev.score > bestEval.score) {
                    bestEval = ev
                    bestCy = cy
                }
            }
            cy += yStep
        }

        if (bestCy == nominalTy) return nominalTy
        val shouldMove = (nominalEval.activeCols == 0 && bestEval.activeCols >= 1) ||
            (bestEval.activeCols >= 2 && bestEval.score > nominalEval.score + 12)
        return if (shouldMove) bestCy else nominalTy
    }

    private fun evaluateCandidateBandY(
        src: PixelSource,
        h: Int,
        l: Int,
        r: Int,
        cy: Int,
        nominalTy: Int,
        yStep: Int,
        halfBand: Int,
        sampledRows: Int,
        lastDy: Int,
        minColoredRows: Int,
        rowGrayHits: IntArray
    ): BandEval {
        for (i in 0 until sampledRows) rowGrayHits[i] = 0
        val xStep = ((r - l) / 48).coerceAtLeast(3)

        var numCols = 0
        var cyanColCnt = 0
        var colorColCnt = 0
        var whiteColCnt = 0
        var veryDarkColCnt = 0
        var darkColCnt = 0
        var fillScore = 0
        var colorScore = 0
        var whiteScore = 0

        var x = l + 4
        val endX = (r - 4).coerceAtLeast(x)
        while (x <= endX) {
            numCols++
            var cyanRows = 0
            var coloredRows = 0
            var brightWhiteRows = 0
            var firstBright = false
            var lastBright = false
            var veryDarkRows = 0
            var darkRows = 0

            var dy = -halfBand
            var rIdx = 0
            while (dy <= halfBand) {
                val y = (cy + dy).coerceIn(0, h - 1)
                val rgb = src.rgb(x, y)
                val cr = (rgb ushr 16) and 0xFF
                val cg = (rgb ushr 8) and 0xFF
                val cb = rgb and 0xFF
                val mx = maxOf(cr, cg, cb)
                val mn = minOf(cr, pgOr(cg), cb)
                val sat = mx - mn

                if (mx in 48..215 && sat < 26) rowGrayHits[rIdx]++
                if (mx <= 16) veryDarkRows++
                if (mx <= 28) darkRows++

                when {
                    isCyanFill(cr, cg, cb) -> cyanRows++
                    sat >= 22 && mx >= 38 -> coloredRows++
                    mx >= 85 && sat < 22 -> {
                        brightWhiteRows++
                        if (dy == -halfBand) firstBright = true
                        if (dy == lastDy) lastBright = true
                    }
                }
                dy += 2
                rIdx++
            }

            when {
                cyanRows >= minColoredRows -> {
                    cyanColCnt++
                    fillScore += cyanRows * 14 + (if (cyanRows == sampledRows) 14 else 0)
                }
                coloredRows >= minColoredRows -> {
                    colorColCnt++
                    colorScore += coloredRows * 12 + (if (coloredRows == sampledRows) 12 else 0)
                }
                brightWhiteRows >= minColoredRows && firstBright && lastBright -> {
                    whiteColCnt++
                    whiteScore += brightWhiteRows * 7
                }
                veryDarkRows == sampledRows -> veryDarkColCnt++
                darkRows == sampledRows -> darkColCnt++
            }
            x += xStep
        }

        if (numCols == 0) return BandEval(-1_000_000, 0, 0)

        var borderRows = 0
        for (i in 0 until sampledRows) {
            if (rowGrayHits[i] * 100 >= numCols * 60) borderRows++
        }
        // Full-width neutral white across >=65% of track is a horizontal bar border, not a target block
        if (whiteColCnt * 100 >= numCols * 65) {
            whiteColCnt = 0
            whiteScore = 0
        }

        val activeCols = cyanColCnt + colorColCnt + whiteColCnt
        if (activeCols == 0) {
            return BandEval(-1_000_000 - abs(cy - nominalTy), 0, borderRows)
        }

        val adjustedColorScore = if (colorColCnt * 100 >= numCols * 88 && cyanColCnt == 0 && veryDarkColCnt == 0) {
            colorScore / 4
        } else {
            colorScore
        }
        val darkBonus = veryDarkColCnt * sampledRows * 3 + darkColCnt * sampledRows
        val borderPenalty = borderRows * numCols * 45
        val distPenalty = (abs(cy - nominalTy) * 3) / yStep
        val total = fillScore + adjustedColorScore + whiteScore + darkBonus - borderPenalty - distPenalty
        return BandEval(total, activeCols, borderRows)
    }

    @Suppress("NOTHING_TO_INLINE")
    private inline fun pgOr(g: Int): Int = g

    /**
     * When uncalibrated 2.17:1 trackX defaults (0.340..0.680) are used on a narrower screen
     * (e.g. 16:9 or 18:9), expands `l..r` outward ONLY if actual track interior pixels
     * (very dark track interior / cyan / target) extend contiguously to a clear outer dialog border.
     */
    private fun maybeExpandAspectTrackBounds(
        src: PixelSource,
        w: Int,
        h: Int,
        l: Int,
        r: Int,
        ty: Int,
        halfBand: Int,
        sampledRows: Int,
        minColoredRows: Int,
        trackX1: Float,
        trackX2: Float
    ): Pair<Int, Int> {
        val aspect = w.toFloat() / h.coerceAtLeast(1).toFloat()
        val xMinNorm = minOf(trackX1, trackX2)
        val xMaxNorm = maxOf(trackX1, trackX2)
        if (aspect >= 2.06f || abs(xMinNorm - REF_TRACK_X1) > 0.015f || abs(xMaxNorm - REF_TRACK_X2) > 0.015f) {
            return l to r
        }

        val scaleX = aspectScaleX(w, h)
        val maxLeft = ((0.500f + (REF_TRACK_X1 - 0.500f) * scaleX - 0.032f) * w).toInt().coerceAtLeast(4)
        val maxRight = ((0.500f + (REF_TRACK_X2 - 0.500f) * scaleX + 0.032f) * w).toInt().coerceAtMost(w - 5)

        fun isTrackInteriorCol(x: Int): Pair<Boolean, Boolean> {
            var veryDark = 0
            var active = 0
            var dy = -halfBand
            while (dy <= halfBand) {
                val y = (ty + dy).coerceIn(0, h - 1)
                val rgb = src.rgb(x, y)
                val cr = (rgb ushr 16) and 0xFF
                val cg = (rgb ushr 8) and 0xFF
                val cb = rgb and 0xFF
                val mx = maxOf(cr, cg, cb)
                val mn = minOf(cr, cg, cb)
                if (mx <= 15) veryDark++
                if (isCyanFill(cr, cg, cb) || ((mx - mn) >= 22 && mx >= 38)) active++
                dy += 2
            }
            val isActive = active >= minColoredRows
            val isInterior = isActive || veryDark == sampledRows
            return isInterior to isActive
        }

        fun hasOuterBoundary(x: Int): Boolean {
            if (x < 2 || x >= w - 2) return false
            var nonDark = 0
            var dy = -halfBand
            while (dy <= halfBand) {
                val y = (ty + dy).coerceIn(0, h - 1)
                val rgb = src.rgb(x, y)
                val mx = maxOf((rgb ushr 16) and 0xFF, (rgb ushr 8) and 0xFF, rgb and 0xFF)
                if (mx >= 19) nonDark++
                dy += 2
            }
            return nonDark >= minColoredRows
        }

        var candL = l
        var sawActiveLeft = false
        var xl = l - 2
        while (xl >= maxLeft) {
            val (interior, active) = isTrackInteriorCol(xl)
            if (!interior) break
            candL = xl
            if (active) sawActiveLeft = true
            xl -= 2
        }
        val finalL = if (candL < l - 4 && (sawActiveLeft || hasOuterBoundary(candL - 2) || hasOuterBoundary(candL - 4))) {
            candL
        } else {
            l
        }

        var candR = r
        var sawActiveRight = false
        var xr = r + 2
        while (xr <= maxRight) {
            val (interior, active) = isTrackInteriorCol(xr)
            if (!interior) break
            candR = xr
            if (active) sawActiveRight = true
            xr += 2
        }
        val finalR = if (candR > r + 4 && (sawActiveRight || hasOuterBoundary(candR + 2) || hasOuterBoundary(candR + 4))) {
            candR
        } else {
            r
        }

        return finalL to finalR
    }

    /**
     * Scans the fishing track for:
     * - Player position (white pointer ▼ above track, fallback: right edge of contiguous left-anchored cyan player bar)
     * - Target block of ANY color (gold, purple, green, red, orange, pink, blue, teal/aqua/cyan, white/gray),
     *   including continuous detection when the player's translucent cyan bar overlaps the target block.
     */
    fun scanMinigame(buf: ByteBuffer, rowStride: Int, ps: Int, w: Int, h: Int): MinigameScan =
        scanMinigame(buf, rowStride, ps, w, h, Config.trackX1, Config.trackY1, Config.trackX2, Config.trackY2)

    /** Pure-JVM RGBA ByteBuffer entrypoint with explicit normalized track bounds. */
    fun scanMinigame(
        buf: ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        trackX1: Float,
        trackY1: Float,
        trackX2: Float,
        trackY2: Float
    ): MinigameScan {
        val src = object : PixelSource {
            override fun rgb(x: Int, y: Int): Int {
                val o = y * rowStride + x * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                return (r shl 16) or (g shl 8) or b
            }
        }
        return scanMinigameCore(src, w, h, trackX1, trackY1, trackX2, trackY2)
    }

    /** Pure-JVM ARGB IntArray entrypoint with explicit or default normalized track bounds. */
    fun scanMinigameArgb(
        argb: IntArray,
        w: Int,
        h: Int,
        trackX1: Float = Config.trackX1,
        trackY1: Float = Config.trackY1,
        trackX2: Float = Config.trackX2,
        trackY2: Float = Config.trackY2
    ): MinigameScan {
        if (argb.size < w * h) return MinigameScan(-1, -1, -1, 0, 0)
        val src = object : PixelSource {
            override fun rgb(x: Int, y: Int): Int = argb[y * w + x]
        }
        return scanMinigameCore(src, w, h, trackX1, trackY1, trackX2, trackY2)
    }

    private fun scanMinigameCore(
        src: PixelSource,
        w: Int,
        h: Int,
        trackX1: Float,
        trackY1: Float,
        trackX2: Float,
        trackY2: Float
    ): MinigameScan {
        if (w < 16 || h < 16) return MinigameScan(-1, -1, -1, 0, 0)
        val rawL = (minOf(trackX1, trackX2) * w).toInt().coerceIn(2, w - 13)
        val rawR = (maxOf(trackX1, trackX2) * w).toInt().coerceIn(rawL + 10, w - 3)
        val nominalTy = (((trackY1 + trackY2) / 2f) * h).toInt().coerceIn(5, h - 6)

        val halfBand = (h * 0.012f).toInt().coerceIn(4, 12)
        var sampledRows = 0
        var lastDy = -halfBand
        run {
            var dy = -halfBand
            while (dy <= halfBand) {
                sampledRows++
                lastDy = dy
                dy += 2
            }
        }
        val minColoredRows = (sampledRows / 2).coerceAtLeast(3)

        // 1. Refine vertical upper-bar center around nominalTy before pointer & bar scanning
        val ty = refineTrackCenterY(
            src, h, rawL, rawR, nominalTy, halfBand, sampledRows, lastDy, minColoredRows
        )

        // 2. Expand horizontal bounds on narrower aspect ratios (16:9 / 18:9) if uncalibrated defaults clip the track
        val (l, r) = maybeExpandAspectTrackBounds(
            src, w, h, rawL, rawR, ty, halfBand, sampledRows, minColoredRows, trackX1, trackX2
        )

        // 3. Locate white diamond pointer ▼ relative to refined upper-bar center ty
        val pointerX = findWhitePointerX(src, w, h, l, r, ty)

        val startX = l + 2
        val endX = r - 2
        if (endX < startX) return MinigameScan(pointerX, -1, -1, l, r, false)
        val colCount = ((endX - startX) / 2) + 1

        val rawCyanRows = IntArray(colCount)
        val satColoredRows = IntArray(colCount)
        val nonCyanColoredRows = IntArray(colCount)
        val brightWhiteRows = IntArray(colCount)
        val neutralWhiteRows = IntArray(colCount)
        val firstRowBright = BooleanArray(colCount)
        val lastRowBright = BooleanArray(colCount)
        val avgR = IntArray(colCount)
        val avgG = IntArray(colCount)
        val avgB = IntArray(colCount)

        // Pass 1: Sample every track column once
        var idx = 0
        var cx = startX
        var darkTrackCols = 0
        while (cx <= endX) {
            var cRows = 0
            var satRows = 0
            var nonCyanRows = 0
            var bwRows = 0
            var nwRows = 0
            var darkRows = 0
            var firstBw = false
            var lastBw = false
            var sumR = 0
            var sumG = 0
            var sumB = 0

            var dy = -halfBand
            while (dy <= halfBand) {
                val y = (ty + dy).coerceIn(0, h - 1)
                val rgb = src.rgb(cx, y)
                val cr = (rgb ushr 16) and 0xFF
                val cg = (rgb ushr 8) and 0xFF
                val cb = rgb and 0xFF
                sumR += cr
                sumG += cg
                sumB += cb

                val mx = maxOf(cr, cg, cb)
                val mn = minOf(cr, cg, cb)
                val sat = mx - mn
                val isCyan = isCyanFill(cr, cg, cb)

                if (mx <= 22) darkRows++
                if (isCyan) cRows++
                if (sat >= 22 && mx >= 38) {
                    satRows++
                    if (!isCyan) nonCyanRows++
                } else if (!isCyan && mx >= 85 && sat < 22) {
                    bwRows++
                    if (dy == -halfBand) firstBw = true
                    if (dy == lastDy) lastBw = true
                }
                if (mn > 120 && sat < 35) nwRows++
                dy += 2
            }

            if (darkRows >= sampledRows - 1) darkTrackCols++

            rawCyanRows[idx] = cRows
            satColoredRows[idx] = satRows
            nonCyanColoredRows[idx] = nonCyanRows
            brightWhiteRows[idx] = bwRows
            neutralWhiteRows[idx] = nwRows
            firstRowBright[idx] = firstBw
            lastRowBright[idx] = lastBw
            avgR[idx] = sumR / sampledRows
            avgG[idx] = sumG / sampledRows
            avgB[idx] = sumB / sampledRows
            idx++
            cx += 2
        }

        // Pass 2A: Lock onto the contiguous left-anchored player cyan bar [l .. cyanRightEdge].
        // Any cyan/teal segment separated from cyanRightEdge by a dark gap >= max(6px, 0.015*w),
        // or starting past the left anchor zone, or lying right of pointerX, is a target block!
        val isPlayerCyanCol = BooleanArray(colCount)
        val centerX = (l + r) / 2
        val centerZoneHalf = (w * 0.055f).toInt().coerceAtLeast(18)
        val ptrPad = (w * 0.006f).toInt().coerceIn(4, 10)
        val maxAllowedCyanX = if (pointerX >= 0) pointerX + ptrPad else r
        val maxStartGap = if (pointerX >= 0) {
            (w * 0.045f).toInt().coerceAtLeast(20)
        } else {
            (w * 0.024f).toInt().coerceAtLeast(12)
        }
        val maxCyanDarkGap = maxOf(6, (w * 0.015f).toInt())
        val maxCyanCountdownBridge = (w * 0.065f).toInt().coerceAtLeast(28)
        val maxCyanOutlineRun = (w * 0.010f).toInt().coerceAtLeast(6)

        var cyanStarted = false
        var cyanRightEdge = -1
        var cyanDarkGapPx = 0
        var cyanCountdownSpanPx = 0
        var cyanOutlineRunPx = 0
        var sawCyanCountdownGlyph = false
        var pendingGapStartIdx = -1
        var baseR = 0
        var baseG = 0
        var baseB = 0
        var baseSamples = 0

        for (i in 0 until colCount) {
            val x = startX + i * 2
            if (x > maxAllowedCyanX) break

            val candidatePureCyan = rawCyanRows[i] >= minColoredRows && rawCyanRows[i] >= nonCyanColoredRows[i]
            val matchesBaseline = if (!candidatePureCyan) {
                false
            } else if (baseSamples < 3) {
                true
            } else {
                val mr = baseR / baseSamples
                val mg = baseG / baseSamples
                val mb = baseB / baseSamples
                (abs(avgR[i] - mr) + abs(avgG[i] - mg) + abs(avgB[i] - mb)) < 46
            }

            if (!cyanStarted) {
                if (x > l + maxStartGap) break
                if (matchesBaseline) {
                    cyanStarted = true
                    isPlayerCyanCol[i] = true
                    cyanRightEdge = x
                    baseR += avgR[i]
                    baseG += avgG[i]
                    baseB += avgB[i]
                    baseSamples++
                }
            } else {
                if (matchesBaseline) {
                    if (pendingGapStartIdx != -1) {
                        for (k in pendingGapStartIdx until i) isPlayerCyanCol[k] = true
                        pendingGapStartIdx = -1
                    }
                    isPlayerCyanCol[i] = true
                    cyanRightEdge = x
                    cyanDarkGapPx = 0
                    cyanCountdownSpanPx = 0
                    cyanOutlineRunPx = 0
                    sawCyanCountdownGlyph = false
                    if (baseSamples < 12) {
                        baseR += avgR[i]
                        baseG += avgG[i]
                        baseB += avgB[i]
                        baseSamples++
                    }
                } else {
                    if (pendingGapStartIdx == -1) pendingGapStartIdx = i
                    val inCenterCountdown = abs(x - centerX) <= centerZoneHalf
                    if (inCenterCountdown && neutralWhiteRows[i] >= 1) {
                        sawCyanCountdownGlyph = true
                        cyanCountdownSpanPx += 2
                        cyanOutlineRunPx = 0
                        if (cyanCountdownSpanPx >= maxCyanCountdownBridge) break
                    } else if (inCenterCountdown && cyanCountdownSpanPx < maxCyanCountdownBridge && cyanOutlineRunPx < maxCyanOutlineRun) {
                        // Allow glyph dark outline and inter-digit gap ("3.5", "10.5") inside center countdown zone;
                        // if no white glyph appears at all, enforce maxCyanDarkGap as well.
                        cyanCountdownSpanPx += 2
                        cyanOutlineRunPx += 2
                        if (!sawCyanCountdownGlyph) {
                            cyanDarkGapPx += 2
                            if (cyanDarkGapPx >= maxCyanDarkGap) break
                        }
                    } else {
                        cyanDarkGapPx += 2
                        if (cyanDarkGapPx >= maxCyanDarkGap) break
                    }
                }
            }
        }

        // Pass 2B: Scan for continuous target block (including teal targets & cyan-over-target overlaps)
        var bestStart = -1
        var bestEnd = -1
        var curStart = -1
        var inCountdownGap = false
        var sawNeutralInGap = false
        var gapWhitePx = 0
        var darkOutlineRun = 0
        var seamGapPx = 0
        var motionGapPx = 0
        val maxWhiteBridge = (w * 0.065f).toInt().coerceAtLeast(20)
        val maxDarkOutlineRun = (w * 0.008f).toInt().coerceAtLeast(4)
        val maxSeamGapPx = (w * 0.005f).toInt().coerceIn(2, 6)
        val maxMotionGapPx = (w * 0.004f).toInt().coerceIn(2, 4)
        val seamRadius = (w * 0.009f).toInt().coerceAtLeast(6)

        for (i in 0 until colCount) {
            val x = startX + i * 2
            val isCyanCol = isPlayerCyanCol[i]
            val inCenterCountdown = abs(x - centerX) <= centerZoneHalf

            // Outside the pure player-cyan span, satColoredRows detects ALL hues (including teal/aqua targets
            // and bright purple-blue (107,110,213) overlap + dark purple (99,36,125) unblended target).
            val effectiveColoredRows = if (isCyanCol) 0 else satColoredRows[i]
            val hasColored = effectiveColoredRows >= minColoredRows
            val bw = brightWhiteRows[i]
            val hasSolidWhiteCenter = bw >= minColoredRows && firstRowBright[i] && lastRowBright[i]
            val targetHere = !isCyanCol && (
                hasColored ||
                    (!inCenterCountdown && bw >= 3) ||
                    (inCenterCountdown && hasSolidWhiteCenter)
                )

            if (targetHere) {
                if (inCountdownGap) {
                    if (!sawNeutralInGap) {
                        // Do not bridge wide center gaps unless neutral countdown text was actually seen
                        curStart = x
                    }
                    inCountdownGap = false
                    sawNeutralInGap = false
                    gapWhitePx = 0
                    darkOutlineRun = 0
                }
                seamGapPx = 0
                motionGapPx = 0
                if (curStart == -1) {
                    curStart = x
                }
                if (x - curStart > bestEnd - bestStart) {
                    bestStart = curStart
                    bestEnd = x
                }
            } else if (
                curStart != -1 &&
                !isCyanCol &&
                !inCountdownGap &&
                seamGapPx < maxSeamGapPx &&
                ((pointerX >= 0 && abs(x - pointerX) <= seamRadius) ||
                    (cyanRightEdge >= 0 && abs(x - cyanRightEdge) <= seamRadius))
            ) {
                // Heal a 1-2px vertical edge seam right at the pointer / cyan bar boundary so the blended overlap half
                // and the unblended target half are never split (checked before the countdown-gap logic)
                seamGapPx += 2
            } else if (
                curStart != -1 &&
                !isCyanCol &&
                !inCountdownGap &&
                !inCenterCountdown &&
                motionGapPx < maxMotionGapPx
            ) {
                // Tolerate a 1-2px single-column motion-blur/flicker gap inside fast-moving or narrow targets
                motionGapPx += 2
            } else if (curStart != -1 && !isCyanCol && inCenterCountdown && gapWhitePx < maxWhiteBridge) {
                seamGapPx = 0
                motionGapPx = 0
                if (neutralWhiteRows[i] >= 1) {
                    inCountdownGap = true
                    sawNeutralInGap = true
                    gapWhitePx += 2
                    darkOutlineRun = 0
                } else if (darkOutlineRun < maxDarkOutlineRun) {
                    // Allow scaled text outline/hollow interior inside center countdown digits ("2.8", "6.3", "10.5")
                    inCountdownGap = true
                    darkOutlineRun += 2
                    gapWhitePx += 2
                } else {
                    curStart = -1
                    inCountdownGap = false
                    sawNeutralInGap = false
                    gapWhitePx = 0
                    darkOutlineRun = 0
                    seamGapPx = 0
                    motionGapPx = 0
                }
            } else {
                curStart = -1
                inCountdownGap = false
                sawNeutralInGap = false
                gapWhitePx = 0
                darkOutlineRun = 0
                seamGapPx = 0
                motionGapPx = 0
            }
        }

        var cyanColCount = 0
        for (c in isPlayerCyanCol) if (c) cyanColCount++
        val hasDarkTrack = (darkTrackCols * 100 / colCount.coerceAtLeast(1)) >= 12 ||
            (cyanColCount * 100 / colCount.coerceAtLeast(1)) >= 20

        val minTargetWidth = (w * 0.005f).toInt().coerceAtLeast(4)
        val targetFound = bestStart != -1 && (bestEnd - bestStart) >= minTargetWidth
        val playerX = when {
            pointerX >= 0 -> pointerX
            cyanRightEdge >= 0 -> cyanRightEdge
            targetFound -> l
            else -> -1
        }

        // True left occlusion occurs only when opaque cyan hides the target's left edge (bestStart sits right at the
        // opaque cyan/player right boundary), whereas translucent overlap exposes targetLeft well to the left of pointerX.
        val clearLeftEdgeBeforePointer = pointerX >= 0 &&
            bestStart > l + 6 &&
            bestStart < pointerX - (w * 0.012f).toInt().coerceAtLeast(8)
        val occludedLeft = targetFound &&
            playerX >= 0 &&
            !clearLeftEdgeBeforePointer &&
            bestStart <= maxOf(playerX, cyanRightEdge) + 6

        return MinigameScan(
            playerX = playerX,
            targetLeft = if (targetFound) bestStart else -1,
            targetRight = if (targetFound) bestEnd else -1,
            trackLeft = l,
            trackRight = r,
            targetOccludedLeft = occludedLeft,
            hasDarkTrack = hasDarkTrack
        )
    }
}
