package com.fishbot

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors
import kotlin.math.abs

class ProjectionService : Service() {
    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null

    private var hudView: View? = null
    private var btnToggle: LinearLayout? = null
    private var ivToggleIcon: ImageView? = null
    private var tvToggleLabel: TextView? = null
    private var tvTelemetryTop: TextView? = null
    private var tvTelemetrySub: TextView? = null
    private var calibration: CalibrationOverlay? = null
    private var barPicker: BarPickerOverlay? = null
    private var biomePicker: BiomeRegionOverlay? = null
    private var pathRecorder: PathRecorderOverlay? = null

    private lateinit var wm: WindowManager
    private lateinit var thread: HandlerThread
    private lateinit var handler: Handler
    private val mainHandler = Handler(Looper.getMainLooper())
    private val macroExecutor = Executors.newSingleThreadExecutor()

    private var capWidth = 0
    private var capHeight = 0
    private var capDpi = 0
    private var screenWidth = 0
    private var screenHeight = 0

    // Fishing runtime state
    private val reelController = ReelController()
    private var inMinigame = false
    private var popupCounted = false
    private var lastStartTapMs = 0L
    private var lastPopupTapMs = 0L
    private var lastActivityMs = 0L
    private var fishingFailsafeFired = false
    private var lastProcessMs = 0L
    private var lastDialogCheckMs = 0L
    private var lastHudRefreshMs = 0L
    private var lastBtnState = StartBtnState.NONE

    // Snapshot mode: 1 = track bounds picker, 2 = biome OCR box picker
    @Volatile private var snapshotMode = 0

    // Low-RAM Biome OCR state (reusable pixel buffer, lazy ML Kit)
    private var lastOcrMs = 0L
    private var ocrBusy = false
    private var ocrRowBuf = IntArray(0)
    private var pendingBiome: String? = null
    private var pendingBiomeHits = 0
    private var lastConfirmedBiome: String? = null
    private val lastSentBiome = HashMap<String, Long>()
    private var recognizerInstance: TextRecognizer? = null

    private fun getRecognizer(): TextRecognizer =
        recognizerInstance ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
            .also { recognizerInstance = it }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startAsForeground()
        val code = intent?.getIntExtra("code", 0) ?: 0
        @Suppress("DEPRECATION")
        val data = intent?.getParcelableExtra<Intent>("data")
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        try {
            wm = getSystemService(WINDOW_SERVICE) as WindowManager
            // Safely clean up any previous session without triggering stale onStop -> stopSelf!
            val oldProj = projection
            val oldCb = projectionCallback
            projection = null
            projectionCallback = null
            if (oldProj != null && oldCb != null) {
                try { oldProj.unregisterCallback(oldCb) } catch (_: Exception) {}
            }
            hideAllOverlays()
            hudView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            hudView = null
            display?.release(); display = null
            reader?.close(); reader = null
            try { oldProj?.stop() } catch (_: Exception) {}
            screenWidth = 0; screenHeight = 0

            Config.load(this)
            if (!::thread.isInitialized || !thread.isAlive) {
                thread = HandlerThread("cap").also { it.start() }
                handler = Handler(thread.looper)
            }

            val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            val newProj = mgr.getMediaProjection(code, data)
            if (newProj == null) {
                Bot.statusText = "Capture failed"
                stopSelf()
                return START_NOT_STICKY
            }
            val cb = object : MediaProjection.Callback() {
                override fun onStop() {
                    if (projection === newProj) stopSelf()
                }
            }
            projection = newProj
            projectionCallback = cb
            newProj.registerCallback(cb, handler)

            setupVirtualDisplay()

            calibration = CalibrationOverlay(this, wm, ::getCurrentScreenSize) {
                Toast.makeText(this, "Saved button positions", Toast.LENGTH_SHORT).show()
            }
            barPicker = BarPickerOverlay(this, wm) { summary ->
                Toast.makeText(this, summary, Toast.LENGTH_SHORT).show()
                updateHudUi()
            }
            biomePicker = BiomeRegionOverlay(this, wm, ::getRecognizer) { summary ->
                Toast.makeText(this, summary, Toast.LENGTH_SHORT).show()
                updateHudUi()
            }
            pathRecorder = PathRecorderOverlay(this, wm, macroExecutor, ::getCurrentScreenSize) { summary ->
                Toast.makeText(this, summary, Toast.LENGTH_SHORT).show()
                updateHudUi()
            }
            showHud()
        } catch (e: Exception) {
            Bot.statusText = "Start err: ${e.javaClass.simpleName}"
            Toast.makeText(this, "${Bot.statusText}: ${e.message}", Toast.LENGTH_LONG).show()
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun hideAllOverlays() {
        calibration?.hide()
        barPicker?.hide()
        biomePicker?.hide()
        pathRecorder?.hide()
    }

    private fun getCurrentScreenSize(): Pair<Int, Int> = Config.getRealScreenSize(this)

    /** Android 14/15-safe VirtualDisplay: create ONCE, resize() + setSurface() on rotation. */
    @Synchronized
    private fun setupVirtualDisplay() {
        val (sw, sh) = getCurrentScreenSize()
        val dpi = resources.displayMetrics.densityDpi
        if (sw <= 0 || sh <= 0) return
        if (sw == screenWidth && sh == screenHeight && display != null) return

        screenWidth = sw
        screenHeight = sh

        val maxSide = maxOf(sw, sh)
        val scale = if (maxSide > 960) 960f / maxSide else 1f
        capWidth = ((sw * scale).toInt() and 0xFFFE).coerceAtLeast(320)
        capHeight = ((sh * scale).toInt() and 0xFFFE).coerceAtLeast(180)
        capDpi = (dpi * scale).toInt().coerceAtLeast(120)

        val newReader = ImageReader.newInstance(capWidth, capHeight, PixelFormat.RGBA_8888, 2)
        attachReaderListener(newReader)

        val existing = display
        if (existing == null) {
            val oldReader = reader
            display = projection?.createVirtualDisplay(
                "fishbot", capWidth, capHeight, capDpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, newReader.surface, null, handler
            )
            reader = newReader
            if (oldReader != null) {
                if (::handler.isInitialized && thread.isAlive) {
                    handler.post { try { oldReader.close() } catch (_: Throwable) {} }
                } else {
                    try { oldReader.close() } catch (_: Throwable) {}
                }
            }
        } else {
            val oldReader = reader
            existing.resize(capWidth, capHeight, capDpi)
            existing.surface = newReader.surface
            reader = newReader
            if (oldReader != null) {
                if (::handler.isInitialized && thread.isAlive) {
                    handler.post { try { oldReader.close() } catch (_: Throwable) {} }
                } else {
                    try { oldReader.close() } catch (_: Throwable) {}
                }
            }
        }
    }

    private fun attachReaderListener(targetReader: ImageReader) {
        targetReader.setOnImageAvailableListener({ r ->
            val img = try { r.acquireLatestImage() } catch (_: Throwable) { null }
                ?: return@setOnImageAvailableListener
            try {
                val now = SystemClock.elapsedRealtime()

                val snap = snapshotMode
                if (snap != 0) {
                    snapshotMode = 0
                    val bmp = copyImageToBitmap(img)
                    mainHandler.post {
                        if (snap == 1) barPicker?.show(bmp) else biomePicker?.show(bmp)
                    }
                    return@setOnImageAvailableListener
                }

                // Always keep Captain Flarg & Sell Confirm dialog status updated while macro is running
                if (Bot.busyMacro && now - lastDialogCheckMs >= 150L) {
                    lastDialogCheckMs = now
                    val p = img.planes[0]
                    Bot.captainDialogVisible = FishingEngine.isCaptainFlargDialogOpen(
                        p.buffer, p.rowStride, p.pixelStride, img.width, img.height
                    )
                    Bot.sellConfirmVisible = FishingEngine.isSellConfirmDialogOpen(
                        p.buffer, p.rowStride, p.pixelStride, img.width, img.height
                    )
                }

                if (Config.biomeAlert && !inMinigame) maybeOcr(img, now)

                if (Bot.running && !Bot.busyMacro) {
                    val minInterval = if (inMinigame) 24L else 180L
                    if (now - lastProcessMs >= minInterval) {
                        lastProcessMs = now
                        processFrame(img, now)
                    }
                }
            } catch (t: Throwable) {
                Bot.statusText = "Err: ${t.javaClass.simpleName}"
                updateHudUi()
            } finally {
                try { img.close() } catch (_: Throwable) {}
            }
        }, handler)
    }

    private fun copyImageToBitmap(img: Image): Bitmap {
        val plane = img.planes[0]
        val pw = plane.rowStride / plane.pixelStride
        plane.buffer.rewind()
        val full = Bitmap.createBitmap(pw, img.height, Bitmap.Config.ARGB_8888)
        full.copyPixelsFromBuffer(plane.buffer)
        return if (pw == img.width) full else {
            val cropped = Bitmap.createBitmap(full, 0, 0, img.width, img.height)
            full.recycle()
            cropped
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::handler.isInitialized && ::thread.isInitialized && thread.isAlive) {
            handler.post { setupVirtualDisplay() }
        }
    }

    private fun maybeOcr(img: Image, now: Long) {
        if (ocrBusy || now - lastOcrMs < 2500L) return
        lastOcrMs = now

        val x0 = (Config.biomeLeft * img.width).toInt().coerceIn(0, img.width - 1)
        val y0 = (Config.biomeTop * img.height).toInt().coerceIn(0, img.height - 1)
        val cw = ((Config.biomeRight - Config.biomeLeft) * img.width).toInt().coerceIn(0, img.width - x0)
        val ch = ((Config.biomeBottom - Config.biomeTop) * img.height).toInt().coerceIn(0, img.height - y0)
        if (cw < 8 || ch < 8) return

        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val ps = plane.pixelStride

        val need = cw * ch
        if (ocrRowBuf.size < need) ocrRowBuf = IntArray(need)
        var dst = 0
        for (row in 0 until ch) {
            val rowOff = (y0 + row) * rowStride + x0 * ps
            for (col in 0 until cw) {
                val o = rowOff + col * ps
                val r = buf.get(o).toInt() and 0xFF
                val g = buf.get(o + 1).toInt() and 0xFF
                val b = buf.get(o + 2).toInt() and 0xFF
                ocrRowBuf[dst++] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
            }
        }

        val crop = Bitmap.createBitmap(cw, ch, Bitmap.Config.ARGB_8888)
        crop.setPixels(ocrRowBuf, 0, cw, 0, 0, cw, ch)
        val pre = BiomeMatcher.preprocessForOcr(crop)
        crop.recycle()

        ocrBusy = true
        getRecognizer().process(InputImage.fromBitmap(pre, 0))
            .addOnSuccessListener { t ->
                pre.recycle(); ocrBusy = false
                handleBiomeOcr(t.text)
            }
            .addOnFailureListener {
                pre.recycle(); ocrBusy = false
            }
    }

    private fun handleBiomeOcr(text: String) {
        val raw = text.replace("\n", " ").trim()
        Bot.lastOcrRaw = raw
        val detected = BiomeMatcher.matchBiome(raw, Config.biomes, allowAnyKnown = true)
        if (detected == null) {
            pendingBiome = null; pendingBiomeHits = 0; return
        }
        if (detected == pendingBiome) pendingBiomeHits++ else { pendingBiome = detected; pendingBiomeHits = 1 }
        if (pendingBiomeHits < 2) return

        val changed = detected != lastConfirmedBiome
        lastConfirmedBiome = detected
        Bot.currentBiome = detected.uppercase()
        updateHudUi()

        val targetHit = BiomeMatcher.matchBiome(detected, Config.biomes, allowAnyKnown = false) ?: return
        val now = SystemClock.elapsedRealtime()
        if (changed && now - (lastSentBiome[targetHit] ?: -300000L) >= 120000L && Config.webhook.isNotBlank()) {
            lastSentBiome[targetHit] = now
            sendDiscord(Config.webhook, "Biome detected: **${targetHit.uppercase()}**")
        }
    }

    private fun startAsForeground() {
        val channelId = "fb"
        val n = if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(
                NotificationChannel(channelId, "FishBot", NotificationManager.IMPORTANCE_LOW)
            )
            Notification.Builder(this, channelId)
                .setContentTitle("FishBot Running")
                .setSmallIcon(R.drawable.ic_lucide_waves)
                .build()
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
                .setContentTitle("FishBot Running")
                .setSmallIcon(R.drawable.ic_lucide_waves)
                .setPriority(Notification.PRIORITY_LOW)
                .build()
        }
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, n)
        }
    }

    /** Draggable 2-row Abyssal Telemetry floating HUD with Lucide icon controls. */
    private fun showHud() {
        val pad = UiKit.dp(this, 6f)
        val gap = UiKit.dp(this, 4f)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(this@ProjectionService, UiKit.BG_HUD, 12f, UiKit.BORDER_HUD, 1f)
            setPadding(pad, pad, pad, pad)
        }

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            Config.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = UiKit.dp(this@ProjectionService, 10f)
            y = UiKit.dp(this@ProjectionService, 44f)
        }

        val dragThreshold = UiKit.dpf(this, 8f)
        var downRawX = 0f; var downRawY = 0f; var startX = 0; var startY = 0; var moved = false
        val dragListener = View.OnTouchListener { v, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = e.rawX; downRawY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downRawX; val dy = e.rawY - downRawY
                    if (!moved && (abs(dx) > dragThreshold || abs(dy) > dragThreshold)) moved = true
                    if (moved) {
                        lp.x = (startX + dx).toInt()
                        lp.y = (startY + dy).toInt()
                        wm.updateViewLayout(root, lp)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) v.performClick(); true }
                else -> false
            }
        }
        root.setOnTouchListener(dragListener)

        // Row 1: Drag handle + START/STOP + live telemetry readout
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val dragHandle = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(UiKit.dp(this@ProjectionService, 2f), UiKit.dp(this@ProjectionService, 4f), UiKit.dp(this@ProjectionService, 5f), UiKit.dp(this@ProjectionService, 4f))
            setOnTouchListener(dragListener)
        }
        dragHandle.addView(UiKit.lucideIcon(this, R.drawable.ic_lucide_grip_vertical, 15f, UiKit.TEXT_MUTED))
        row1.addView(dragHandle)

        val toggleWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(UiKit.dp(this@ProjectionService, 9f), UiKit.dp(this@ProjectionService, 5f), UiKit.dp(this@ProjectionService, 10f), UiKit.dp(this@ProjectionService, 5f))
            setOnClickListener {
                Config.load(this@ProjectionService)
                if (!Bot.running && BotAccessibilityService.instance == null) {
                    Bot.statusText = "Accessibility OFF"
                    updateHudUi()
                    Toast.makeText(this@ProjectionService, "Enable FishBot in Accessibility settings", Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                Bot.running = !Bot.running
                popupCounted = false
                resetMinigameState()
                if (Bot.running) {
                    hideAllOverlays()
                    Bot.startTimeMs = SystemClock.elapsedRealtime()
                    lastActivityMs = Bot.startTimeMs
                    fishingFailsafeFired = false
                    lastStartTapMs = 0L
                    Bot.statusText = "Scanning..."
                    handler.post { setupVirtualDisplay() }
                } else {
                    Bot.statusText = "Paused"
                    Bot.trackingDebug = ""
                }
                updateHudUi()
            }
        }
        val toggleIcon = UiKit.lucideIcon(this, R.drawable.ic_lucide_play, 13f, UiKit.TEXT_ON_ACCENT)
        val toggleLabel = TextView(this).apply {
            text = "START"
            setTextColor(UiKit.TEXT_ON_ACCENT)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(UiKit.dp(this@ProjectionService, 4f), 0, 0, 0)
        }
        toggleWrap.addView(toggleIcon)
        toggleWrap.addView(toggleLabel)
        UiKit.attachPressMotion(toggleWrap, 0.96f)
        btnToggle = toggleWrap
        ivToggleIcon = toggleIcon
        tvToggleLabel = toggleLabel
        row1.addView(toggleWrap)

        val telemetryCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@ProjectionService, 8f), 0, UiKit.dp(this@ProjectionService, 4f), 0)
            setOnTouchListener(dragListener)
            setOnClickListener {
                Bot.catchCount = 0; Bot.failCount = 0; updateHudUi()
                Toast.makeText(this@ProjectionService, "Catch count reset to 0", Toast.LENGTH_SHORT).show()
            }
        }
        val topLine = TextView(this).apply {
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            maxLines = 1
        }
        val subLine = TextView(this).apply {
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
            typeface = Typeface.MONOSPACE
            maxLines = 1
        }
        telemetryCol.addView(topLine)
        telemetryCol.addView(subLine)
        tvTelemetryTop = topLine
        tvTelemetrySub = subLine
        row1.addView(telemetryCol)
        root.addView(row1)

        // Row 2: Compact Lucide tool pills
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(this@ProjectionService, 5f), 0, 0)
        }
        fun hudTool(
            iconRes: Int,
            label: String?,
            iconTint: Int,
            bgColor: Int = UiKit.BG_INPUT,
            borderColor: Int = UiKit.BORDER_SUBTLE,
            isLast: Boolean = false,
            onClick: () -> Unit
        ): LinearLayout = UiKit.iconPill(
            ctx = this,
            iconRes = iconRes,
            label = label,
            bgColor = bgColor,
            borderColor = borderColor,
            iconTint = iconTint,
            textColor = UiKit.TEXT_PRIMARY,
            iconSizeDp = 12.5f,
            textSizeSp = 10f,
            padH = if (label == null) 7f else 7.5f,
            padV = 5f,
            radiusDp = 7f,
            pressedScale = 0.96f,
            onClick = onClick
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { if (!isLast) rightMargin = gap }
        }

        row2.addView(hudTool(R.drawable.ic_lucide_crosshair, "Align", UiKit.ACCENT_CYAN) {
            val wasOpen = calibration?.isShowing == true
            hideAllOverlays()
            if (!wasOpen) { Bot.running = false; updateHudUi(); calibration?.show() }
        })
        row2.addView(hudTool(R.drawable.ic_lucide_sliders_horizontal, "Track", UiKit.ACCENT_AMBER) {
            Bot.running = false; hideAllOverlays(); updateHudUi()
            handler.post { setupVirtualDisplay(); snapshotMode = 1 }
        })
        row2.addView(
            hudTool(
                R.drawable.ic_lucide_route,
                "Path",
                UiKit.ACCENT_CYAN,
                bgColor = UiKit.ACCENT_CYAN_BG,
                borderColor = UiKit.ACCENT_CYAN_BORDER
            ) {
                val wasOpen = pathRecorder?.isShowing == true
                hideAllOverlays()
                if (!wasOpen) { Bot.running = false; updateHudUi(); pathRecorder?.show() }
            }
        )
        row2.addView(hudTool(R.drawable.ic_lucide_compass, "Biome", UiKit.ACCENT_EMERALD) {
            Bot.running = false; hideAllOverlays(); updateHudUi()
            handler.post { setupVirtualDisplay(); snapshotMode = 2 }
        })
        row2.addView(hudTool(R.drawable.ic_lucide_coins, "Sell", UiKit.ACCENT_AMBER) {
            if (Bot.busyMacro) return@hudTool
            Config.load(this)
            triggerSellAndReturn(forceManual = !Bot.running, exitFishingFirst = (lastBtnState == StartBtnState.RED_EXIT))
        })
        row2.addView(
            hudTool(
                R.drawable.ic_lucide_x,
                null,
                UiKit.ACCENT_CRIMSON,
                bgColor = UiKit.ACCENT_CRIMSON_BG,
                borderColor = UiKit.ACCENT_CRIMSON_BORDER,
                isLast = true
            ) {
                Bot.running = false
                stopSelf()
            }
        )
        root.addView(row2)

        wm.addView(root, lp)
        UiKit.animateOverlayReveal(root)
        hudView = root
        updateHudUi()
    }

    private fun updateHudUi() {
        mainHandler.post {
            val running = Bot.running
            btnToggle?.background = UiKit.roundedBg(
                this,
                if (running) UiKit.ACCENT_CRIMSON_SOLID else UiKit.ACCENT_EMERALD,
                8f
            )
            val ink = if (running) Color.WHITE else UiKit.TEXT_ON_ACCENT
            ivToggleIcon?.setImageResource(if (running) R.drawable.ic_lucide_square else R.drawable.ic_lucide_play)
            ivToggleIcon?.setColorFilter(ink, PorterDuff.Mode.SRC_IN)
            tvToggleLabel?.text = if (running) "STOP" else "START"
            tvToggleLabel?.setTextColor(ink)

            val targetStr = if (Config.autoSell) "${Bot.catchCount}/${Config.sellAfterCatches}" else "${Bot.catchCount}"
            val runSec = if (running && Bot.startTimeMs > 0L) (SystemClock.elapsedRealtime() - Bot.startTimeMs) / 1000L else 0L
            val timeStr = String.format("%02d:%02d", runSec / 60L, runSec % 60L)
            val dbg = if (Bot.trackingDebug.isNotEmpty()) " | ${Bot.trackingDebug}" else ""
            tvTelemetryTop?.text = "CATCH $targetStr | ${Bot.currentBiome}$dbg"
            tvTelemetrySub?.text = "$timeStr | ${Bot.statusText}"
        }
    }

    private fun triggerTapStartFish() {
        if (Bot.busyMacro) return
        Bot.busyMacro = true
        lastStartTapMs = SystemClock.elapsedRealtime()
        macroExecutor.execute {
            try {
                Bot.statusText = "Pressing Fish..."
                updateHudUi()
                // Brief load delay so the Fishing dialog finishes animating before tapping Fish
                Thread.sleep(400L)
                if (!Bot.running) return@execute
                val (sw, sh) = getCurrentScreenSize()
                MacroRunner.tapStartFish(sw, sh)
                lastStartTapMs = SystemClock.elapsedRealtime()
                Bot.statusText = "Waiting for bite..."
            } catch (_: InterruptedException) {
            } finally {
                Bot.busyMacro = false
                updateHudUi()
            }
        }
    }

    private fun triggerClosePopup(caught: Boolean) {
        if (Bot.busyMacro) return
        Bot.busyMacro = true
        lastPopupTapMs = SystemClock.elapsedRealtime()
        lastActivityMs = lastPopupTapMs
        fishingFailsafeFired = false
        resetMinigameState()

        if (!popupCounted) {
            popupCounted = true
            if (caught) {
                Bot.catchCount++
                Bot.totalCatches++
                Bot.statusText = "Caught #${Bot.catchCount}!"
            } else {
                Bot.failCount++
                Bot.statusText = "Failed - closing..."
            }
        } else {
            Bot.statusText = "Closing popup..."
        }
        updateHudUi()

        macroExecutor.execute {
            try {
                // Brief load delay so Roblox finishes animating/loading the result modal before tapping X
                Thread.sleep(450L)
                if (!Bot.running) return@execute
                val (sw, sh) = getCurrentScreenSize()
                BotAccessibilityService.instance?.tapBlocking(
                    Config.popupCloseX * sw, Config.popupCloseY * sh, 100L
                )
                Thread.sleep(450L)
                lastPopupTapMs = SystemClock.elapsedRealtime()
                Bot.statusText = if (Bot.running) "Ready for next cast" else "Paused"
            } catch (_: InterruptedException) {
            } finally {
                Bot.busyMacro = false
                updateHudUi()
            }
        }
    }

    private fun triggerFishingFailsafe() {
        if (Bot.busyMacro) return
        Bot.busyMacro = true
        fishingFailsafeFired = true
        macroExecutor.execute {
            try {
                val (sw, sh) = getCurrentScreenSize()
                MacroRunner.runFishingFailsafe(sw, sh) { st -> Bot.statusText = st; updateHudUi() }
            } finally {
                Bot.busyMacro = false
                updateHudUi()
            }
        }
    }

    private fun triggerSellAndReturn(forceManual: Boolean, exitFishingFirst: Boolean) {
        if (Bot.busyMacro) return
        Bot.busyMacro = true
        resetMinigameState()
        fishingFailsafeFired = false
        macroExecutor.execute {
            try {
                val (sw, sh) = getCurrentScreenSize()
                MacroRunner.runSellAndReturn(sw, sh, forceManual, exitFishingFirst) { st ->
                    Bot.statusText = st
                    updateHudUi()
                }
                lastStartTapMs = 0L
                lastActivityMs = SystemClock.elapsedRealtime()
            } finally {
                Bot.busyMacro = false
                updateHudUi()
            }
        }
    }

    private fun processFrame(img: Image, now: Long) {
        val (sw, sh) = getCurrentScreenSize()
        if (sw != screenWidth || sh != screenHeight) {
            setupVirtualDisplay()
            return
        }

        val plane = img.planes[0]
        val buf = plane.buffer
        val rowStride = plane.rowStride
        val ps = plane.pixelStride
        val w = img.width
        val h = img.height

        // 0. Check "Fish Caught!" / "Fishing Failed" result popup first
        val popup = FishingEngine.detectResultPopup(buf, rowStride, ps, w, h)
        if (popup != ResultPopup.NONE) {
            if (inMinigame) resetMinigameState()
            Bot.trackingDebug = ""
            if (now - lastPopupTapMs >= 1500L) {
                triggerClosePopup(caught = (popup == ResultPopup.CAUGHT))
            }
            return
        }
        popupCounted = false

        // 0.5. Before entering a new minigame, ALWAYS check for Blue "Fish" button so we cast
        //      cleanly and never false-enter "Reeling..." on the idle Fishing menu.
        //      (RED_EXIT is still checked ONLY after scanMinigame confirms !activeInMinigame.)
        val preBtnState = if (!inMinigame) {
            FishingEngine.detectStartButton(buf, rowStride, ps, w, h)
        } else {
            StartBtnState.NONE
        }
        if (!inMinigame && preBtnState == StartBtnState.BLUE_FISH) {
            lastBtnState = StartBtnState.BLUE_FISH
            Bot.trackingDebug = ""
            if (Config.autoSell && Bot.catchCount >= Config.sellAfterCatches) {
                triggerSellAndReturn(forceManual = false, exitFishingFirst = false)
                return
            }
            if (Config.autoCast && now - lastStartTapMs >= 2000L) triggerTapStartFish()
            return
        }

        // 1. Scan fishing minigame bar BEFORE checking RED_EXIT so terrain behind the
        //    semi-transparent dialog can NEVER hijack or block an active minigame!
        val scan = FishingEngine.scanMinigame(buf, rowStride, ps, w, h)
        val canEnterOrContinueMinigame = inMinigame || isGenuineNewMinigame(buf, rowStride, ps, w, h, scan)
        val decision = if (canEnterOrContinueMinigame) {
            reelController.step(scan, now, Config.reelTapMs, Config.reverseControl)
        } else {
            null
        }

        if (decision != null && decision.activeInMinigame) {
            // Active minigame: dynamic discrete tap-and-release tracking of target block!
            lastActivityMs = now
            fishingFailsafeFired = false
            inMinigame = true
            Bot.statusText = "Reeling..."

            if (decision.shouldTap) {
                val sent = BotAccessibilityService.instance?.tapBurst(
                    Config.reelX * sw,
                    Config.reelY * sh,
                    decision.tapCount,
                    decision.tapPeriodMs,
                    decision.tapDurationMs
                ) == true
                if (sent) reelController.markTapDispatched(now, decision)
            } else if (decision.errorNorm < 0f) {
                BotAccessibilityService.instance?.cancelPendingTaps()
            }

            Bot.trackingDebug = "P:${scan.playerPct}% -> T:${scan.targetPct}%${if (decision.shouldTap) " x${decision.tapCount}" else ""}"
            if (now - lastHudRefreshMs > 180L) {
                lastHudRefreshMs = now
                updateHudUi()
            }
            return
        }

        // Not in an active minigame: stop any queued taps immediately
        BotAccessibilityService.instance?.cancelPendingTaps()
        val wasInMinigame = inMinigame
        if (wasInMinigame) resetMinigameState()

        // 2. Check Blue "Fish" vs Red "Exit" button ONLY when NOT in an active minigame
        val btnState = if (!wasInMinigame) {
            preBtnState
        } else {
            FishingEngine.detectStartButton(buf, rowStride, ps, w, h)
        }
        lastBtnState = btnState
        if (btnState != StartBtnState.NONE) {
            Bot.trackingDebug = ""

            if (Config.autoSell && Bot.catchCount >= Config.sellAfterCatches) {
                triggerSellAndReturn(forceManual = false, exitFishingFirst = (btnState == StartBtnState.RED_EXIT))
                return
            }
            if (btnState == StartBtnState.BLUE_FISH) {
                if (Config.autoCast && now - lastStartTapMs >= 2000L) triggerTapStartFish()
            } else {
                if (Bot.statusText != "Waiting for bite...") {
                    Bot.statusText = "Waiting for bite..."
                    updateHudUi()
                }
                checkFailsafes(now, exitFishing = true)
            }
            return
        }

        // 3. Idle / scanning fallback
        Bot.trackingDebug = "P:${if (scan.hasPlayer) "${scan.playerPct}%" else "--"} -> T:${if (scan.hasTarget) "${scan.targetPct}%" else "--"}"
        if (now - lastHudRefreshMs > 300L) {
            lastHudRefreshMs = now
            updateHudUi()
        }
        checkFailsafes(now, exitFishing = false)
    }

    /**
     * Guards initial entry into a new minigame so idle Fishing dialog prompt sentences
     * ("Location · Sol's World - Main Island" / "I wonder how many I'll catch today...")
     * or full-width open-world terrain do not false-trigger reeling before a fish bites.
     * Requires both a plausible target width, genuine black track interior (>=25% of track),
     * and absence of scattered outer white prompt text.
     */
    private fun isGenuineNewMinigame(
        buf: java.nio.ByteBuffer,
        rowStride: Int,
        ps: Int,
        w: Int,
        h: Int,
        scan: MinigameScan
    ): Boolean {
        if (!scan.hasTarget) return false
        val trackSpan = (scan.trackRight - scan.trackLeft).coerceAtLeast(1)
        val targetSpan = scan.targetRight - scan.targetLeft
        if (targetSpan < (trackSpan * 0.04f).toInt().coerceAtLeast(8)) return false
        if (targetSpan > (trackSpan * 0.78f).toInt()) return false

        val ty = (((Config.trackY1 + Config.trackY2) / 2f) * h).toInt().coerceIn(6, h - 7)
        val halfBand = (h * 0.022f).toInt().coerceIn(6, 22)
        val innerHalf = (h * 0.008f).toInt().coerceIn(2, 6)
        val l = scan.trackLeft.coerceIn(2, w - 5)
        val r = scan.trackRight.coerceIn(l + 2, w - 3)
        val centerX = (l + r) / 2
        val czHalf = (w * 0.055f).toInt().coerceAtLeast(18)

        var outerWhiteTransitions = 0
        var prevWhite = false
        var totalCols = 0
        var darkTrackCols = 0
        var x = l + 2
        while (x <= r - 2) {
            totalCols++
            var hasWhite = false
            var dy = -halfBand
            while (dy <= halfBand) {
                val y = (ty + dy).coerceIn(0, h - 1)
                val o = y * rowStride + x * ps
                val cr = buf.get(o).toInt() and 0xFF
                val cg = buf.get(o + 1).toInt() and 0xFF
                val cb = buf.get(o + 2).toInt() and 0xFF
                val mx = maxOf(cr, cg, cb)
                val mn = minOf(cr, cg, cb)
                if (mn > 140 && (mx - mn) < 35) {
                    hasWhite = true
                    break
                }
                dy += 2
            }
            if (hasWhite && !prevWhite && abs(x - centerX) > czHalf) {
                outerWhiteTransitions++
                if (outerWhiteTransitions >= 6) return false
            }
            prevWhite = hasWhite

            var darkRows = 0
            for (iy in intArrayOf(-innerHalf, 0, innerHalf)) {
                val y = (ty + iy).coerceIn(0, h - 1)
                val o = y * rowStride + x * ps
                val cr = buf.get(o).toInt() and 0xFF
                val cg = buf.get(o + 1).toInt() and 0xFF
                val cb = buf.get(o + 2).toInt() and 0xFF
                if (maxOf(cr, cg, cb) <= 24) darkRows++
            }
            if (darkRows >= 2) darkTrackCols++

            x += 2
        }
        return totalCols > 0 && (darkTrackCols.toFloat() / totalCols) >= 0.25f
    }

    private fun checkFailsafes(now: Long, exitFishing: Boolean) {
        if (lastActivityMs == 0L) { lastActivityMs = now; return }
        val idleSec = (now - lastActivityMs) / 1000L
        if (idleSec >= Config.pathingFailsafeSec) {
            if (Config.webhook.isNotBlank()) sendDiscord(Config.webhook, "FishBot: Pathing failsafe after ${idleSec}s.")
            triggerSellAndReturn(forceManual = false, exitFishingFirst = exitFishing)
        } else if (idleSec >= Config.fishingFailsafeSec && !fishingFailsafeFired) {
            triggerFishingFailsafe()
        }
    }

    private fun resetMinigameState() {
        BotAccessibilityService.instance?.cancelPendingTaps()
        inMinigame = false
        reelController.reset()
    }

    override fun onDestroy() {
        Bot.running = false
        Bot.busyMacro = false
        BotAccessibilityService.instance?.cancelPendingTaps()
        hideAllOverlays()
        hudView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        val p = projection; val cb = projectionCallback
        projection = null; projectionCallback = null
        if (p != null && cb != null) try { p.unregisterCallback(cb) } catch (_: Exception) {}
        display?.release(); reader?.close(); try { p?.stop() } catch (_: Exception) {}
        recognizerInstance?.close(); recognizerInstance = null
        ocrRowBuf = IntArray(0)
        macroExecutor.shutdownNow()
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }
}
