package com.solsaio.fishmacro

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max

/**
 * SolsFish v2 Engine:
 * - No blind Fish/Exit clicking (Sol's RNG auto-casts while in Fishing mode)
 * - Waits at low power (~6 FPS) until the solid cyan reel bar appears (ignoring "Bite!" banner)
 * - Rapid-taps neutral sky area ("Click / Touch Screen to Reel") while cyan bar is active
 * - Cleanly stops tapping when catch finishes, waits through "Fish Caught!" popup, then resumes
 */
class MacroEngineService : Service() {

    companion object {
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"
        private const val CHANNEL_ID = "sols_fish_v2_channel"
        private const val NOTIF_ID = 7702

        @Volatile
        var isServiceRunning = false
            private set
    }

    private enum class State { IDLE, WAITING_REEL, REELING, POST_CATCH_COOLDOWN }

    private lateinit var wm: WindowManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private lateinit var captureThread: HandlerThread
    private lateinit var captureHandler: Handler

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var screenW = 1920
    private var screenH = 1080
    private var screenDpi = 320

    private val analyzer = FishBarAnalyzer()
    @Volatile
    private var macroActive = false
    private var state = State.IDLE
    private var stateSinceMs = 0L
    private var activeStreak = 0
    private var missingStreak = 0
    private var caughtCount = 0

    // Floating control bar UI
    private var panelView: LinearLayout? = null
    private var statusText: TextView? = null
    private var toggleBtn: Button? = null

    // Calibration overlay
    private var calibratorRoot: FrameLayout? = null

    private val loopRunnable = object : Runnable {
        override fun run() {
            if (!macroActive) return
            val delayMs = try {
                stepMacro()
            } catch (_: Exception) {
                250L
            }
            if (macroActive) {
                captureHandler.postDelayed(this, delayMs)
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        isServiceRunning = true
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        captureThread = HandlerThread("SolsFishCaptureV2").apply { start() }
        captureHandler = Handler(captureThread.looper)
        updateScreenMetrics()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()

        val resultCode = intent?.getIntExtra(EXTRA_RESULT_CODE, Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        }

        if (resultCode == Activity.RESULT_OK && resultData != null) {
            setupMediaProjection(resultCode, resultData)
            showFloatingPanel()
        } else {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startForegroundCompat() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                "SolsFish Macro v2 Engine",
                NotificationManager.IMPORTANCE_LOW
            )
            nm.createNotificationChannel(ch)
        }
        val notif = Notification.Builder(this, CHANNEL_ID)
            .setContentTitle("SolsFish Macro v2 dang chay")
            .setContentText("Vao che do cau ca trong Roblox roi bam START.")
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIF_ID, notif)
        }
    }

    private fun updateScreenMetrics() {
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        screenW = dm.widthPixels
        screenH = dm.heightPixels
        screenDpi = dm.densityDpi
    }

    private fun setupMediaProjection(code: Int, data: Intent) {
        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data)
        mediaProjection = mp

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopMacro()
                stopSelf()
            }
        }, mainHandler)

        rebuildVirtualDisplay()
    }

    private fun rebuildVirtualDisplay() {
        updateScreenMetrics()
        virtualDisplay?.release()
        imageReader?.close()

        val reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "SolsFishDisplayV2",
            screenW,
            screenH,
            screenDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            captureHandler
        )
    }

    private fun stepMacro(): Long {
        val acc = FishAccessibilityService.instance
        if (acc == null) {
            updateStatus("Chua bat Tro nang!")
            stopMacro()
            return 500L
        }

        // Detect portrait <-> landscape rotation
        val dm = DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getRealMetrics(dm)
        if (dm.widthPixels != screenW || dm.heightPixels != screenH) {
            rebuildVirtualDisplay()
            return 300L
        }

        val now = System.currentTimeMillis()
        val barNorm = Prefs.getBarRect(this)
        val barPx = Rect(
            (barNorm.left * screenW).toInt(),
            (barNorm.top * screenH).toInt(),
            (barNorm.right * screenW).toInt(),
            (barNorm.bottom * screenH).toInt()
        )
        val (tapNx, tapNy) = Prefs.getTapPoint(this)

        val image = imageReader?.acquireLatestImage()
        if (image == null) {
            return if (state == State.REELING) 50L else 180L
        }

        val frame = try {
            analyzer.analyze(image, barPx)
        } finally {
            image.close()
        }

        if (frame.cannotFishRed && state == State.WAITING_REEL) {
            acc.stopRapidTap()
            updateStatus("Day tui! ($caughtCount con)")
            stopMacro()
            return 500L
        }

        when (state) {
            State.WAITING_REEL -> {
                if (frame.reelingActive) {
                    activeStreak++
                    if (activeStreak >= 2) {
                        state = State.REELING
                        stateSinceMs = now
                        missingStreak = 0
                        activeStreak = 0
                        acc.startRapidTap(
                            tapNx * screenW,
                            tapNy * screenH,
                            Prefs.getTapIntervalMs(this)
                        )
                        updateStatus("Dang keo! (#${caughtCount + 1})")
                        return 50L
                    }
                    return 60L
                } else {
                    activeStreak = 0
                    return 160L // ~6 FPS low power while waiting for bite
                }
            }

            State.REELING -> {
                if (frame.reelingActive) {
                    missingStreak = 0
                    return 50L // ~20 FPS check while rapid-tapping runs on Accessibility thread
                } else {
                    missingStreak++
                    // Confirm bar is truly gone (~350ms) before stopping
                    if (missingStreak >= 7) {
                        acc.stopRapidTap()
                        caughtCount++
                        state = State.POST_CATCH_COOLDOWN
                        stateSinceMs = now
                        missingStreak = 0
                        updateStatus("Xong #$caughtCount! Cho ca moi...")
                        return 300L
                    }
                    return 50L
                }
            }

            State.POST_CATCH_COOLDOWN -> {
                // Wait 2.0s for "Fish Caught!" popup to finish & auto-cast to resume
                if (now - stateSinceMs >= 2000L) {
                    state = State.WAITING_REEL
                    stateSinceMs = now
                    activeStreak = 0
                    updateStatus("Cho ca can... ($caughtCount)")
                }
                return 250L
            }

            State.IDLE -> return 300L
        }
    }

    private fun startMacro() {
        if (FishAccessibilityService.instance == null) {
            Toast.makeText(this, "Hay bat quyen Tro nang (SolsFish Touch Engine) truoc!", Toast.LENGTH_LONG).show()
            return
        }
        macroActive = true
        state = State.WAITING_REEL
        stateSinceMs = System.currentTimeMillis()
        activeStreak = 0
        missingStreak = 0
        mainHandler.post {
            toggleBtn?.text = "STOP"
            toggleBtn?.setBackgroundColor(Color.parseColor("#C93B3B"))
        }
        updateStatus("Cho ca can... ($caughtCount)")
        captureHandler.removeCallbacks(loopRunnable)
        captureHandler.post(loopRunnable)
    }

    private fun stopMacro() {
        macroActive = false
        state = State.IDLE
        captureHandler.removeCallbacks(loopRunnable)
        FishAccessibilityService.instance?.stopRapidTap()
        mainHandler.post {
            toggleBtn?.text = "START"
            toggleBtn?.setBackgroundColor(Color.parseColor("#0891B2"))
        }
        updateStatus("San sang ($caughtCount)")
    }

    private fun updateStatus(text: String) {
        mainHandler.post { statusText?.text = text }
    }

    // =========================================================================
    // FLOATING OVERLAY CONTROL BAR
    // =========================================================================
    private fun showFloatingPanel() {
        if (panelView != null) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(18, 12, 18, 12)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E6141824"))
                cornerRadius = 24f
                setStroke(2, Color.parseColor("#06B6D4"))
            }
        }

        val st = TextView(this).apply {
            text = "San sang (0)"
            setTextColor(Color.parseColor("#E6E9F2"))
            textSize = 12f
            setPadding(6, 0, 14, 0)
        }
        statusText = st

        val btnStart = Button(this).apply {
            text = "START"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#0891B2"))
            setPadding(16, 4, 16, 4)
            setOnClickListener { if (macroActive) stopMacro() else startMacro() }
        }
        toggleBtn = btnStart

        val btnCal = Button(this).apply {
            text = "CAN KHUNG"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#5865F2"))
            setPadding(14, 4, 14, 4)
            setOnClickListener {
                stopMacro()
                showCalibratorOverlay()
            }
        }

        val btnExit = Button(this).apply {
            text = "X"
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#3A3F52"))
            setPadding(12, 4, 12, 4)
            setOnClickListener {
                stopMacro()
                stopSelf()
            }
        }

        val lpBtn = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = 8 }

        container.addView(st)
        container.addView(btnStart, lpBtn)
        container.addView(btnCal, lpBtn)
        container.addView(btnExit, lpBtn)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 40
            y = 70
        }

        var dX = 0f
        var dY = 0f
        var initX = 0
        var initY = 0
        st.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    dX = ev.rawX; dY = ev.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (ev.rawX - dX).toInt()
                    params.y = initY + (ev.rawY - dY).toInt()
                    wm.updateViewLayout(container, params)
                    true
                }
                else -> false
            }
        }

        panelView = container
        wm.addView(container, params)
    }

    // =========================================================================
    // SIMPLIFIED VISUAL CALIBRATOR (ONLY 1 BAR BOX + 1 TAP POINT)
    // =========================================================================
    private fun showCalibratorOverlay() {
        if (calibratorRoot != null) return
        updateScreenMetrics()

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#55000000"))
        }

        val barNorm = Prefs.getBarRect(this)
        val (tapNx, tapNy) = Prefs.getTapPoint(this)

        // 1. Draggable Cyan Reel Bar Box
        val barW = max(160, ((barNorm.right - barNorm.left) * screenW).toInt())
        val barH = max(32, ((barNorm.bottom - barNorm.top) * screenH).toInt())
        val barView = TextView(this).apply {
            text = "BOC DUNG THANH XANH NGOC (REEL BAR)"
            gravity = Gravity.CENTER
            textSize = 10f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#4406B6D4"))
                setStroke(4, Color.parseColor("#06B6D4"))
            }
        }
        val barLp = FrameLayout.LayoutParams(barW, barH).apply {
            leftMargin = (barNorm.left * screenW).toInt()
            topMargin = (barNorm.top * screenH).toInt()
        }
        attachDrag(barView, barLp, root)
        root.addView(barView, barLp)

        // 2. Draggable Tap Spot (Purple — place on empty sky away from UI)
        val tapView = TextView(this).apply {
            text = "TAP"
            gravity = Gravity.CENTER
            textSize = 11f
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#998B5CF6"))
                setStroke(4, Color.parseColor("#A78BFA"))
            }
        }
        val tapLp = FrameLayout.LayoutParams(86, 86).apply {
            leftMargin = (tapNx * screenW - 43).toInt().coerceAtLeast(0)
            topMargin = (tapNy * screenH - 43).toInt().coerceAtLeast(0)
        }
        attachDrag(tapView, tapLp, root)
        root.addView(tapView, tapLp)

        // Top action buttons: Save / Cancel
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(16, 16, 16, 16)
        }
        val btnSave = Button(this).apply {
            text = "LUU KHUNG"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2B7A4B"))
            setOnClickListener {
                Prefs.setBarRect(
                    this@MacroEngineService,
                    RectF(
                        barLp.leftMargin.toFloat() / screenW,
                        barLp.topMargin.toFloat() / screenH,
                        (barLp.leftMargin + barLp.width).toFloat() / screenW,
                        (barLp.topMargin + barLp.height).toFloat() / screenH
                    )
                )
                Prefs.setTapPoint(
                    this@MacroEngineService,
                    (tapLp.leftMargin + tapLp.width / 2f) / screenW,
                    (tapLp.topMargin + tapLp.height / 2f) / screenH
                )
                closeCalibratorOverlay()
                Toast.makeText(this@MacroEngineService, "Da luu khung thanh cau ca!", Toast.LENGTH_SHORT).show()
            }
        }
        val btnCancel = Button(this).apply {
            text = "HUY"
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#C93B3B"))
            setOnClickListener { closeCalibratorOverlay() }
        }
        val btnLp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = 12 }
        actions.addView(btnSave)
        actions.addView(btnCancel, btnLp)

        root.addView(
            actions,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
        )

        val overlayLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        )
        calibratorRoot = root
        wm.addView(root, overlayLp)
    }

    private fun closeCalibratorOverlay() {
        calibratorRoot?.let {
            try { wm.removeView(it) } catch (_: Exception) {}
        }
        calibratorRoot = null
    }

    private fun attachDrag(view: View, lp: FrameLayout.LayoutParams, parent: FrameLayout) {
        var startX = 0f
        var startY = 0f
        var origL = 0
        var origT = 0
        view.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = ev.rawX; startY = ev.rawY
                    origL = lp.leftMargin; origT = lp.topMargin
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.leftMargin = (origL + (ev.rawX - startX).toInt()).coerceIn(0, screenW - lp.width)
                    lp.topMargin = (origT + (ev.rawY - startY).toInt()).coerceIn(0, screenH - lp.height)
                    parent.updateViewLayout(view, lp)
                    true
                }
                else -> false
            }
        }
    }

    override fun onDestroy() {
        stopMacro()
        closeCalibratorOverlay()
        panelView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        panelView = null
        virtualDisplay?.release()
        imageReader?.close()
        mediaProjection?.stop()
        captureThread.quitSafely()
        isServiceRunning = false
        super.onDestroy()
    }
}
