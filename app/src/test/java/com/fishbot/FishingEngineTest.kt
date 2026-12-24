package com.fishbot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.InputStream
import java.nio.ByteBuffer
import kotlin.math.abs

class FishingEngineTest {

    private data class FrameData(
        val width: Int,
        val height: Int,
        val rgba: ByteBuffer,
        val argb: IntArray
    )

    private fun loadFrame(resourceName: String): FrameData {
        val stream = javaClass.getResourceAsStream("/frames/$resourceName")
        assertNotNull("Missing test resource /frames/$resourceName", stream)
        // AGP compiles unit tests against android.jar (which omits java.awt/javax.imageio symbols),
        // while the JVM test runner executes on JBR with java.desktop present.
        val imageIoClass = Class.forName("javax.imageio.ImageIO")
        val readMethod = imageIoClass.getMethod("read", InputStream::class.java)
        val img = stream!!.use { readMethod.invoke(null, it) }
        assertNotNull("ImageIO.read returned null for /frames/$resourceName", img)

        val bufImgClass = Class.forName("java.awt.image.BufferedImage")
        val w = bufImgClass.getMethod("getWidth").invoke(img) as Int
        val h = bufImgClass.getMethod("getHeight").invoke(img) as Int
        val argb = IntArray(w * h)
        bufImgClass.getMethod(
            "getRGB",
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            IntArray::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType
        ).invoke(img, 0, 0, w, h, argb, 0, w)

        val rgba = argbToRgbaBuffer(argb, w, h)
        return FrameData(w, h, rgba, argb)
    }

    private fun argbToRgbaBuffer(argb: IntArray, w: Int, h: Int): ByteBuffer {
        val buf = ByteBuffer.allocateDirect(w * h * 4)
        for (i in 0 until w * h) {
            val px = argb[i]
            buf.put(((px ushr 16) and 0xFF).toByte()) // R
            buf.put(((px ushr 8) and 0xFF).toByte())  // G
            buf.put((px and 0xFF).toByte())           // B
            buf.put(((px ushr 24) and 0xFF).toByte()) // A
        }
        buf.rewind()
        return buf
    }

    private fun packRgb(r: Int, g: Int, b: Int, a: Int = 255): Int =
        ((a and 0xFF) shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

    private fun fillRect(
        argb: IntArray,
        w: Int,
        h: Int,
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        color: Int
    ) {
        val cx1 = x1.coerceIn(0, w - 1)
        val cx2 = x2.coerceIn(0, w - 1)
        val cy1 = y1.coerceIn(0, h - 1)
        val cy2 = y2.coerceIn(0, h - 1)
        if (cx2 < cx1 || cy2 < cy1) return
        for (y in cy1..cy2) {
            val row = y * w
            for (x in cx1..cx2) {
                argb[row + x] = color
            }
        }
    }

    private fun buildSyntheticBarFrame(
        w: Int = 960,
        h: Int = 432,
        trackX1: Float = 0.340f,
        trackY1: Float = 0.635f,
        trackX2: Float = 0.680f,
        trackY2: Float = 0.635f,
        playerNorm: Float? = null,
        targetLeftNorm: Float? = null,
        targetRightNorm: Float? = null,
        targetColor: Int = packRgb(200, 160, 40),
        centerTextColumns: IntRange? = null
    ): FrameData {
        val argb = IntArray(w * h) { packRgb(10, 14, 24) }
        val l = (trackX1 * w).toInt()
        val r = (trackX2 * w).toInt()
        val ty = (((trackY1 + trackY2) / 2f) * h).toInt()
        val span = (r - l).coerceAtLeast(10)
        val barHalfH = (h * 0.018f).toInt().coerceAtLeast(7)

        // Track dark interior
        fillRect(argb, w, h, l, ty - barHalfH, r, ty + barHalfH, packRgb(4, 5, 10))

        // Colored target block
        if (targetLeftNorm != null && targetRightNorm != null) {
            val tx1 = (l + targetLeftNorm * span).toInt()
            val tx2 = (l + targetRightNorm * span).toInt()
            fillRect(argb, w, h, tx1, ty - barHalfH, tx2, ty + barHalfH, targetColor)
        }

        // Cyan player bar + white diamond pointer above track
        if (playerNorm != null) {
            val px = (l + playerNorm * span).toInt().coerceIn(l, r)
            fillRect(argb, w, h, l, ty - barHalfH, px, ty + barHalfH, packRgb(30, 160, 170))
            val py1 = (ty - (0.060f * h).toInt()).coerceAtLeast(0)
            val py2 = (ty - (0.028f * h).toInt()).coerceAtLeast(py1 + 4)
            fillRect(argb, w, h, px - 4, py1, px + 4, py2, packRgb(240, 240, 240))
        }

        // Optional neutral white center countdown glyphs (simulating "2.8" / "6.3" / "10.5")
        if (centerTextColumns != null) {
            fillRect(
                argb, w, h,
                centerTextColumns.first, ty - 4,
                centerTextColumns.last, ty + 4,
                packRgb(230, 230, 230)
            )
        }

        return FrameData(w, h, argbToRgbaBuffer(argb, w, h), argb)
    }

    @Test
    fun minigameGoldRealFrame_detectsPlayerAndGoldTarget() {
        val frame = loadFrame("minigame_gold.jpg")
        val scan = FishingEngine.scanMinigame(
            frame.rgba, frame.width * 4, 4, frame.width, frame.height,
            0.340f, 0.635f, 0.680f, 0.635f
        )
        val scanArgb = FishingEngine.scanMinigameArgb(
            frame.argb, frame.width, frame.height,
            0.340f, 0.635f, 0.680f, 0.635f
        )
        val scanDefault = FishingEngine.scanMinigame(
            frame.rgba, frame.width * 4, 4, frame.width, frame.height
        )

        for (s in listOf(scan, scanArgb, scanDefault)) {
            assertTrue("Expected player to be detected in minigame_gold.jpg", s.hasPlayer)
            assertTrue("Expected target to be detected in minigame_gold.jpg", s.hasTarget)
            assertTrue("Expected playerPct in 15..35, got ${s.playerPct}", s.playerPct in 15..35)
            assertTrue("Expected targetPct in 55..75, got ${s.targetPct}", s.targetPct in 55..75)
            assertTrue("Expected playerX (${s.playerX}) < targetLeft (${s.targetLeft})", s.playerX < s.targetLeft)
            assertFalse("Expected gold target not to be left-occluded", s.targetOccludedLeft)
        }
        assertEquals(scan, scanArgb)
    }

    @Test
    fun minigamePurpleTextRealFrame_spansPurpleBlockWithoutCollapsingOnCountdown() {
        val frame = loadFrame("minigame_purple_text.jpg")
        val scan = FishingEngine.scanMinigame(
            frame.rgba, frame.width * 4, 4, frame.width, frame.height,
            0.340f, 0.635f, 0.680f, 0.635f
        )
        val scanArgb = FishingEngine.scanMinigameArgb(
            frame.argb, frame.width, frame.height,
            0.340f, 0.635f, 0.680f, 0.635f
        )

        for (s in listOf(scan, scanArgb)) {
            assertTrue("Expected player to be detected in minigame_purple_text.jpg", s.hasPlayer)
            assertTrue("Expected purple target to be detected in minigame_purple_text.jpg", s.hasTarget)
            assertTrue("Expected playerPct in 35..54, got ${s.playerPct}", s.playerPct in 35..54)
            assertTrue("Expected targetPct in 42..58, got ${s.targetPct}", s.targetPct in 42..58)
            val widthPx = s.targetRight - s.targetLeft
            assertTrue(
                "Expected purple target width >= 35px across '6.3' text, got $widthPx (${s.targetLeft}..${s.targetRight})",
                widthPx >= 35
            )
        }
        assertEquals(scan, scanArgb)
    }

    @Test
    fun multiColorTargets_areDetectedAccurately() {
        data class ColorCase(val name: String, val rgb: Int)

        val cases = listOf(
            ColorCase("gold", packRgb(190, 155, 40)),
            ColorCase("purple", packRgb(135, 95, 215)),
            ColorCase("green", packRgb(45, 195, 85)),
            ColorCase("red", packRgb(215, 55, 55)),
            ColorCase("orange", packRgb(230, 130, 35)),
            ColorCase("pink", packRgb(225, 95, 175)),
            ColorCase("blue", packRgb(55, 110, 235)),
            ColorCase("white_gray", packRgb(185, 185, 190))
        )

        for (tc in cases) {
            val frame = buildSyntheticBarFrame(
                playerNorm = 0.25f,
                targetLeftNorm = 0.60f,
                targetRightNorm = 0.76f,
                targetColor = tc.rgb
            )
            val scanBuf = FishingEngine.scanMinigame(
                frame.rgba, frame.width * 4, 4, frame.width, frame.height,
                0.340f, 0.635f, 0.680f, 0.635f
            )
            val scanArgb = FishingEngine.scanMinigameArgb(
                frame.argb, frame.width, frame.height,
                0.340f, 0.635f, 0.680f, 0.635f
            )
            assertEquals("RGBA vs ARGB mismatch for ${tc.name}", scanBuf, scanArgb)
            assertTrue("Missing player for ${tc.name}", scanBuf.hasPlayer)
            assertTrue("Missing target for ${tc.name}", scanBuf.hasTarget)
            assertTrue("playerPct out of range for ${tc.name}: ${scanBuf.playerPct}", scanBuf.playerPct in 22..28)
            assertTrue("targetPct out of range for ${tc.name}: ${scanBuf.targetPct}", scanBuf.targetPct in 65..71)
            assertFalse("Unexpected left occlusion for ${tc.name}", scanBuf.targetOccludedLeft)
        }
    }

    @Test
    fun centerCountdownTextBridging_and_overlayLineImmunity_and_leftOcclusion() {
        // 1. Target enclosing center countdown text (40%..62% with neutral text over 48%..53%)
        val w = 960
        val h = 432
        val l = (0.340f * w).toInt()
        val r = (0.680f * w).toInt()
        val center = (l + r) / 2
        val bridgedFrame = buildSyntheticBarFrame(
            w = w, h = h,
            playerNorm = 0.15f,
            targetLeftNorm = 0.38f,
            targetRightNorm = 0.62f,
            targetColor = packRgb(135, 95, 215),
            centerTextColumns = (center - 16)..(center + 16)
        )
        val bridgedScan = FishingEngine.scanMinigameArgb(
            bridgedFrame.argb, w, h, 0.340f, 0.635f, 0.680f, 0.635f
        )
        assertTrue(bridgedScan.hasTarget)
        val expectedSpan = ((0.62f - 0.38f) * (r - l)).toInt()
        assertTrue(
            "Expected bridged target width near $expectedSpan, got ${bridgedScan.targetRight - bridgedScan.targetLeft}",
            abs((bridgedScan.targetRight - bridgedScan.targetLeft) - expectedSpan) <= 10
        )

        // 2. Target ending BEFORE center countdown digits must NOT absorb the countdown digits
        val adjacentFrame = buildSyntheticBarFrame(
            w = w, h = h,
            playerNorm = 0.10f,
            targetLeftNorm = 0.28f,
            targetRightNorm = 0.44f,
            targetColor = packRgb(200, 160, 40),
            centerTextColumns = (center - 12)..(center + 12)
        )
        val adjacentScan = FishingEngine.scanMinigameArgb(
            adjacentFrame.argb, w, h, 0.340f, 0.635f, 0.680f, 0.635f
        )
        assertTrue(adjacentScan.hasTarget)
        assertTrue(
            "Expected targetRight (${adjacentScan.targetRight}) <= center ($center) without absorbing countdown digits",
            adjacentScan.targetRight <= center
        )

        // 3. Thin 2px horizontal overlay line (e.g. BarPickerOverlay border) must NOT register as target
        val overlayOnly = buildSyntheticBarFrame(w = w, h = h, playerNorm = 0.20f)
        val ty = (0.635f * h).toInt()
        fillRect(overlayOnly.argb, w, h, l + 10, ty, r - 10, ty + 1, packRgb(0, 210, 225))
        val overlayScan = FishingEngine.scanMinigameArgb(
            overlayOnly.argb, w, h, 0.340f, 0.635f, 0.680f, 0.635f
        )
        assertFalse("2px overlay border line must not create a false target", overlayScan.hasTarget)

        // 4. Partial cyan overlap from the left sets targetOccludedLeft == true and preserves right edge
        val occludedFrame = buildSyntheticBarFrame(
            w = w, h = h,
            playerNorm = 0.56f,
            targetLeftNorm = 0.48f,
            targetRightNorm = 0.66f,
            targetColor = packRgb(190, 155, 40)
        )
        val occludedScan = FishingEngine.scanMinigameArgb(
            occludedFrame.argb, w, h, 0.340f, 0.635f, 0.680f, 0.635f
        )
        assertTrue(occludedScan.hasPlayer)
        assertTrue(occludedScan.hasTarget)
        assertTrue("Expected targetOccludedLeft == true when cyan overlaps target left edge", occludedScan.targetOccludedLeft)
        val expectedRight = (l + 0.66f * (r - l)).toInt()
        assertTrue(
            "Expected targetRight (${occludedScan.targetRight}) near $expectedRight",
            abs(occludedScan.targetRight - expectedRight) <= 6
        )
    }

    @Test
    fun startButtonsAndResultPopups_realFrames() {
        val startFish = loadFrame("start_fish.jpg")
        assertEquals(
            StartBtnState.BLUE_FISH,
            FishingEngine.detectStartButton(startFish.rgba, startFish.width * 4, 4, startFish.width, startFish.height)
        )
        assertEquals(
            ResultPopup.NONE,
            FishingEngine.detectResultPopup(startFish.rgba, startFish.width * 4, 4, startFish.width, startFish.height)
        )

        val startExit = loadFrame("start_exit.jpg")
        assertEquals(
            StartBtnState.RED_EXIT,
            FishingEngine.detectStartButton(startExit.rgba, startExit.width * 4, 4, startExit.width, startExit.height)
        )
        assertEquals(
            ResultPopup.NONE,
            FishingEngine.detectResultPopup(startExit.rgba, startExit.width * 4, 4, startExit.width, startExit.height)
        )

        val popupCaught = loadFrame("popup_caught.jpg")
        assertEquals(
            ResultPopup.CAUGHT,
            FishingEngine.detectResultPopup(popupCaught.rgba, popupCaught.width * 4, 4, popupCaught.width, popupCaught.height)
        )

        val popupFailed = loadFrame("popup_failed.jpg")
        assertEquals(
            ResultPopup.FAILED,
            FishingEngine.detectResultPopup(popupFailed.rgba, popupFailed.width * 4, 4, popupFailed.width, popupFailed.height)
        )

        for (mgName in listOf("minigame_gold.jpg", "minigame_purple_text.jpg")) {
            val mg = loadFrame(mgName)
            assertEquals(
                "Expected ResultPopup.NONE on $mgName",
                ResultPopup.NONE,
                FishingEngine.detectResultPopup(mg.rgba, mg.width * 4, 4, mg.width, mg.height)
            )
            assertEquals(
                "Expected StartBtnState.NONE on $mgName",
                StartBtnState.NONE,
                FishingEngine.detectStartButton(mg.rgba, mg.width * 4, 4, mg.width, mg.height)
            )
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Multi-phone aspect ratio, trackY offset, teal/cyan targets, and cyan-purple overlap
    // ---------------------------------------------------------------------------------------------

    private val REF_ASPECT = 1024f / 472f

    /** Centered Roblox UI scales with screen height, so normalized X shrinks/grows around 0.5. */
    private fun aspectX(refX: Float, w: Int, h: Int): Float =
        0.5f + (refX - 0.5f) * (REF_ASPECT / (w.toFloat() / h))

    private data class BarGeom(val l: Int, val r: Int, val ty: Int, val halfH: Int) {
        val span: Int get() = r - l
        fun xAt(norm: Float): Int = (l + norm * span).toInt()
    }

    /**
     * Renders a phone-sized minigame frame. The TRUE bar sits at [trueTrackY]; the caller passes a
     * (possibly offset) configured trackY to the scanner. Includes the thin bottom progress bar
     * ~0.075h below the main bar, as in the real game.
     */
    private fun buildPhoneFrame(
        w: Int,
        h: Int,
        trueTrackY: Float = 0.635f,
        playerNorm: Float?,
        targetLeftNorm: Float?,
        targetRightNorm: Float?,
        targetColor: Int,
        drawPointer: Boolean = true,
        cyanColor: Int = packRgb(35, 161, 173),
        overlapColor: Int? = null
    ): Pair<FrameData, BarGeom> {
        val argb = IntArray(w * h) { packRgb(10, 14, 24) }
        val l = (aspectX(0.340f, w, h) * w).toInt()
        val r = (aspectX(0.680f, w, h) * w).toInt()
        val ty = (trueTrackY * h).toInt()
        val halfH = (h * 0.014f).toInt().coerceAtLeast(5) // ~0.028h thick upper bar
        val g = BarGeom(l, r, ty, halfH)

        // Dark bar interior with a slightly lighter 2px border
        fillRect(argb, w, h, l - 2, ty - halfH - 2, r + 2, ty + halfH + 2, packRgb(40, 42, 52))
        fillRect(argb, w, h, l, ty - halfH, r, ty + halfH, packRgb(4, 5, 10))

        // Thin bottom progress bar (~0.075h below), partially filled green
        val pby = ty + (0.075f * h).toInt()
        val pbh = (0.004f * h).toInt().coerceAtLeast(2)
        fillRect(argb, w, h, l, pby - pbh, r, pby + pbh, packRgb(30, 30, 36))
        fillRect(argb, w, h, l, pby - pbh, l + (0.45f * (r - l)).toInt(), pby + pbh, packRgb(80, 200, 90))

        var tx1 = -1
        var tx2 = -1
        if (targetLeftNorm != null && targetRightNorm != null) {
            tx1 = g.xAt(targetLeftNorm)
            tx2 = g.xAt(targetRightNorm)
            fillRect(argb, w, h, tx1, ty - halfH, tx2, ty + halfH, targetColor)
        }
        if (playerNorm != null) {
            val px = g.xAt(playerNorm).coerceIn(l, r)
            fillRect(argb, w, h, l, ty - halfH, px, ty + halfH, cyanColor)
            if (overlapColor != null && tx1 >= 0 && px >= tx1) {
                fillRect(argb, w, h, tx1, ty - halfH, minOf(px, tx2), ty + halfH, overlapColor)
            }
            if (drawPointer) {
                val py1 = ty - (0.060f * h).toInt()
                val py2 = ty - (0.024f * h).toInt()
                val half = (w * 0.003f).toInt().coerceAtLeast(4)
                fillRect(argb, w, h, px - half, py1, px + half, py2, packRgb(240, 240, 240))
            }
        }
        return FrameData(w, h, argbToRgbaBuffer(argb, w, h), argb) to g
    }

    private fun scanPhone(f: FrameData, configuredTrackY: Float): MinigameScan {
        val x1 = aspectX(0.340f, f.width, f.height)
        val x2 = aspectX(0.680f, f.width, f.height)
        val viaBuf = FishingEngine.scanMinigame(f.rgba, f.width * 4, 4, f.width, f.height, x1, configuredTrackY, x2, configuredTrackY)
        val viaArgb = FishingEngine.scanMinigameArgb(f.argb, f.width, f.height, x1, configuredTrackY, x2, configuredTrackY)
        assertEquals("RGBA vs ARGB scan mismatch ${f.width}x${f.height} trackY=$configuredTrackY", viaBuf, viaArgb)
        return viaBuf
    }

    private val PHONES = listOf(1920 to 1080, 2160 to 1080, 2400 to 1080)
    private val TRACK_Y_OFFSETS = listOf(-0.025f, -0.012f, 0f, 0.012f, 0.025f)

    @Test
    fun multiPhoneAspect_withTrackYOffset_detectsPlayerAndTarget() {
        val colors = listOf(
            "gold" to packRgb(190, 155, 40),
            "purple" to packRgb(135, 95, 215),
            "red" to packRgb(215, 55, 55),
            "teal" to packRgb(40, 185, 165)
        )
        val failures = mutableListOf<String>()
        for ((w, h) in PHONES) for (dy in TRACK_Y_OFFSETS) for ((name, color) in colors) {
            val (frame, _) = buildPhoneFrame(
                w, h, playerNorm = 0.25f, targetLeftNorm = 0.60f, targetRightNorm = 0.76f, targetColor = color
            )
            val s = scanPhone(frame, 0.635f + dy)
            val ok = s.hasPlayer && s.hasTarget && s.playerPct in 22..28 && s.targetPct in 65..71 && s.playerX < s.targetLeft
            if (!ok) failures += "${w}x${h} dy=${dy}h $name -> $s (P=${s.playerPct} T=${s.targetPct})"
        }
        assertTrue("Multi-phone/trackY-offset failures (${failures.size}):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun multiPhoneAspect_noTarget_andProgressBarOnly_noFalseTarget() {
        val failures = mutableListOf<String>()
        for ((w, h) in PHONES) for (dy in TRACK_Y_OFFSETS) {
            val (frame, _) = buildPhoneFrame(
                w, h, playerNorm = 0.30f, targetLeftNorm = null, targetRightNorm = null, targetColor = 0
            )
            val s = scanPhone(frame, 0.635f + dy)
            if (s.hasTarget) failures += "${w}x${h} dy=${dy}h false target from progress bar/border: $s"
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun tealCyanColoredTargets_areNotMistakenForPlayerFill() {
        val tealish = listOf(
            "teal" to packRgb(40, 180, 170),
            "aqua" to packRgb(60, 205, 205),
            "cyan_blue" to packRgb(30, 145, 195),
            "green_blue" to packRgb(40, 170, 140),
            "same_as_player" to packRgb(35, 161, 173)
        )
        val failures = mutableListOf<String>()
        for ((w, h) in listOf(960 to 432) + PHONES) for ((name, color) in tealish) for (pointer in listOf(true, false)) {
            val (frame, g) = buildPhoneFrame(
                w, h, playerNorm = 0.25f, targetLeftNorm = 0.60f, targetRightNorm = 0.76f,
                targetColor = color, drawPointer = pointer
            )
            val s = scanPhone(frame, 0.635f)
            val tol = maxOf(6, (0.015f * g.span).toInt())
            val targetOk = s.hasTarget && s.targetPct in 65..71 &&
                abs(s.targetLeft - g.xAt(0.60f)) <= tol && abs(s.targetRight - g.xAt(0.76f)) <= tol
            val playerOk = if (pointer) s.hasPlayer && s.playerPct in 22..28 else (!s.hasPlayer || s.playerPct in 20..30)
            if (!targetOk || !playerOk) failures += "${w}x${h} $name pointer=$pointer -> $s (P=${s.playerPct} T=${s.targetPct})"
        }
        assertTrue("Teal/cyan target failures (${failures.size}):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun cyanPurpleOverlap_blendedAndUnblendedTargetPixels_formOneBlock() {
        // Real pixel dump: cyan (35,161,173) over dark purple (99,36,125) blends to (107,110,213)
        val failures = mutableListOf<String>()
        for ((w, h) in listOf(1024 to 472) + PHONES) for (dy in listOf(-0.02f, 0f, 0.02f)) for (playerNorm in listOf(0.50f, 0.56f, 0.62f)) {
            val (frame, g) = buildPhoneFrame(
                w, h, playerNorm = playerNorm, targetLeftNorm = 0.46f, targetRightNorm = 0.68f,
                targetColor = packRgb(99, 36, 125), overlapColor = packRgb(107, 110, 213)
            )
            val s = scanPhone(frame, 0.635f + dy)
            val tol = maxOf(6, (0.015f * g.span).toInt())
            val tl = g.xAt(0.46f)
            val tr = g.xAt(0.68f)
            val ok = s.hasPlayer && s.hasTarget &&
                abs(s.playerX - g.xAt(playerNorm)) <= tol &&
                abs(s.targetRight - tr) <= tol &&
                s.targetLeft <= tl + tol && // blended overlap pixels count as target, no split at the pointer
                abs(s.targetCenter - (tl + tr) / 2f) <= tol
            if (!ok) failures += "${w}x${h} dy=${dy}h p=$playerNorm -> $s (expected target $tl..$tr)"
        }
        assertTrue("Cyan-purple overlap failures (${failures.size}):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    /**
     * Re-frames a real 1024x472 capture as another aspect ratio with the same height: centered Roblox
     * UI keeps its pixel size, so narrower phones crop the sides and wider phones add margins.
     */
    private fun reframeToAspect(src: FrameData, aspect: Float): FrameData {
        val h = src.height
        val w = (h * aspect).toInt()
        val off = (src.width - w) / 2 // >0 crop, <0 pad
        val argb = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val sx = (x + off).coerceIn(0, src.width - 1)
            argb[y * w + x] = if (x + off in 0 until src.width) src.argb[y * src.width + sx] else packRgb(12, 14, 20)
        }
        return FrameData(w, h, argbToRgbaBuffer(argb, w, h), argb)
    }

    @Test
    fun realFrames_reframedTo16x9_18x9_20x9_keepDetectionsAndZeroFalsePositives() {
        val failures = mutableListOf<String>()
        val fish = loadFrame("start_fish.jpg")
        val exit = loadFrame("start_exit.jpg")
        val caught = loadFrame("popup_caught.jpg")
        val failed = loadFrame("popup_failed.jpg")
        val gold = loadFrame("minigame_gold.jpg")
        val purple = loadFrame("minigame_purple_text.jpg")
        for (aspect in listOf(16f / 9f, 18f / 9f, 20f / 9f)) {
            fun start(f: FrameData) = reframeToAspect(f, aspect).let { FishingEngine.detectStartButton(it.rgba, it.width * 4, 4, it.width, it.height) }
            fun popup(f: FrameData) = reframeToAspect(f, aspect).let { FishingEngine.detectResultPopup(it.rgba, it.width * 4, 4, it.width, it.height) }
            val tag = String.format("%.2f:1", aspect)
            if (start(fish) != StartBtnState.BLUE_FISH) failures += "$tag start_fish -> ${start(fish)}"
            if (start(exit) != StartBtnState.RED_EXIT) failures += "$tag start_exit -> ${start(exit)}"
            if (popup(caught) != ResultPopup.CAUGHT) failures += "$tag popup_caught -> ${popup(caught)}"
            if (popup(failed) != ResultPopup.FAILED) failures += "$tag popup_failed -> ${popup(failed)}"
            for ((n, f) in listOf("start_fish" to fish, "start_exit" to exit, "minigame_gold" to gold, "minigame_purple_text" to purple)) {
                if (popup(f) != ResultPopup.NONE) failures += "$tag $n false popup ${popup(f)}"
            }
            for ((n, f) in listOf("popup_caught" to caught, "popup_failed" to failed, "minigame_gold" to gold, "minigame_purple_text" to purple)) {
                if (start(f) != StartBtnState.NONE) failures += "$tag $n false start ${start(f)}"
            }
            // Minigame bar in the re-framed capture, scanned with aspect-adapted track X
            val rg = reframeToAspect(gold, aspect)
            val sx1 = aspectX(0.340f, rg.width, rg.height)
            val sx2 = aspectX(0.680f, rg.width, rg.height)
            val sg = FishingEngine.scanMinigameArgb(rg.argb, rg.width, rg.height, sx1, 0.635f, sx2, 0.635f)
            if (!(sg.hasPlayer && sg.hasTarget && sg.playerPct in 12..38 && sg.targetPct in 52..78)) failures += "$tag minigame_gold scan -> $sg"
        }
        assertTrue("Re-framed real-frame failures (${failures.size}):\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    @Test
    fun warmTanBrownSand_atStartButton_doesNotTriggerRedExit_whileRealButtonsPass() {
        val sandColors = listOf(
            "tan_140_110_60" to packRgb(140, 110, 60),
            "brown_120_85_45" to packRgb(120, 85, 45),
            "warm_sand_155_115_65" to packRgb(155, 115, 65),
            "dark_dirt_95_68_38" to packRgb(95, 68, 38)
        )
        val failures = mutableListOf<String>()
        for ((w, h) in listOf(1024 to 472) + PHONES) {
            for ((name, sandRgb) in sandColors) {
                // Full-screen warm tan/brown beach sand behind semi-transparent minigame box
                val argb = IntArray(w * h) { sandRgb }
                // Also test with dark dialog header above startY to ensure backdrop check alone isn't masking a color bug
                val sx = (aspectX(0.405f, w, h) * w).toInt()
                val sy = (0.749f * h).toInt()
                fillRect(argb, w, h, sx - (0.06f * w).toInt(), sy - (0.14f * h).toInt(), sx + (0.20f * w).toInt(), sy - (0.05f * h).toInt(), packRgb(14, 16, 22))
                val buf = argbToRgbaBuffer(argb, w, h)
                val state = FishingEngine.detectStartButton(buf, w * 4, 4, w, h)
                if (state != StartBtnState.NONE) {
                    failures += "${w}x${h} $name -> $state (expected NONE)"
                }
            }
        }
        assertTrue("Warm sand false StartBtnState detections:\n" + failures.joinToString("\n"), failures.isEmpty())

        // Confirm real start_exit.jpg and start_fish.jpg still detect accurately
        val startExit = loadFrame("start_exit.jpg")
        assertEquals(
            StartBtnState.RED_EXIT,
            FishingEngine.detectStartButton(startExit.rgba, startExit.width * 4, 4, startExit.width, startExit.height)
        )
        val startFish = loadFrame("start_fish.jpg")
        assertEquals(
            StartBtnState.BLUE_FISH,
            FishingEngine.detectStartButton(startFish.rgba, startFish.width * 4, 4, startFish.width, startFish.height)
        )
    }
}
