package com.fishbot

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.ExecutorService

/**
 * Interactive on-screen Path Recorder with Jump+Move toggle across all 8 directions.
 * Uses rotated Lucide arrow vectors for directional controls and crisp glass styling.
 */
class PathRecorderOverlay(
    private val context: Context,
    private val wm: WindowManager,
    private val executor: ExecutorService,
    private val screenSizeProvider: () -> Pair<Int, Int>,
    private val onSaved: (String) -> Unit
) {
    private var rootView: View? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private val steps = mutableListOf<WalkStep>()
    private var stepDurationMs = 700L
    private var jumpEnabled = false
    private var busy = false

    var isShowing = false
        private set

    fun show() {
        if (isShowing) return
        isShowing = true
        steps.clear()
        jumpEnabled = false

        val pad = UiKit.dp(context, 8f)
        val gap = UiKit.dp(context, 4f)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundedBg(context, UiKit.BG_HUD_DEEP, 12f, UiKit.BORDER_HUD, 1f)
            setPadding(pad, pad, pad, pad)
        }

        lateinit var tvPath: TextView
        lateinit var btnJumpToggle: LinearLayout
        lateinit var ivJumpIcon: ImageView
        lateinit var tvJumpLabel: TextView
        val durButtons = LinkedHashMap<Long, TextView>()

        fun refreshText() {
            mainHandler.post {
                for ((ms, tv) in durButtons) {
                    val active = (ms == stepDurationMs)
                    tv.background = UiKit.roundedBg(
                        context,
                        if (active) UiKit.ACCENT_CYAN_BG else UiKit.BG_INPUT,
                        7f,
                        if (active) UiKit.ACCENT_CYAN else UiKit.BORDER_SUBTLE,
                        1f
                    )
                    tv.setTextColor(if (active) UiKit.ACCENT_CYAN else UiKit.TEXT_SECONDARY)
                }

                btnJumpToggle.background = UiKit.roundedBg(
                    context,
                    if (jumpEnabled) UiKit.ACCENT_AMBER else UiKit.BG_INPUT,
                    7f,
                    if (jumpEnabled) UiKit.ACCENT_AMBER else UiKit.BORDER_SUBTLE,
                    1f
                )
                val jumpInk = if (jumpEnabled) UiKit.TEXT_ON_ACCENT else UiKit.TEXT_SECONDARY
                ivJumpIcon.setColorFilter(if (jumpEnabled) UiKit.TEXT_ON_ACCENT else UiKit.ACCENT_AMBER, PorterDuff.Mode.SRC_IN)
                tvJumpLabel.setTextColor(jumpInk)
                tvJumpLabel.text = if (jumpEnabled) "Jump ON" else "Jump OFF"

                val preview = if (steps.isEmpty()) "(empty - tap arrows to move & record)"
                else steps.takeLast(5).joinToString(", ") { it.toToken() }
                tvPath.text = "Path (${steps.size}): $preview"
            }
        }

        fun runAndRecord(baseDir: String, dx: Float, dy: Float) {
            if (busy) return
            if (BotAccessibilityService.instance == null) {
                Toast.makeText(context, "Accessibility is OFF", Toast.LENGTH_SHORT).show()
                return
            }
            busy = true
            val ms = stepDurationMs
            val withJump = jumpEnabled
            val dirName = if (withJump) "jump+$baseDir" else baseDir
            val step = WalkStep(
                dirName = dirName,
                dx = dx,
                dy = dy,
                durationMs = ms,
                jumpMs = if (withJump) (ms * 0.85f).toLong().coerceAtLeast(100L) else 0L
            )
            steps.add(step)
            refreshText()
            executor.execute {
                try {
                    val (w, h) = screenSizeProvider()
                    MacroRunner.executeSingleStep(step, w, h)
                } finally {
                    busy = false
                }
            }
        }

        fun dirButton(rotationDeg: Float, baseDir: String, dx: Float, dy: Float): LinearLayout {
            val btn = LinearLayout(context).apply {
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                background = UiKit.roundedBg(context, UiKit.BG_INPUT, 8f, UiKit.BORDER_SUBTLE, 1f)
                layoutParams = LinearLayout.LayoutParams(
                    UiKit.dp(context, 40f),
                    UiKit.dp(context, 34f)
                ).apply { setMargins(gap / 2, gap / 2, gap / 2, gap / 2) }
                setOnClickListener { runAndRecord(baseDir, dx, dy) }
            }
            btn.addView(
                UiKit.lucideIcon(
                    ctx = context,
                    resId = R.drawable.ic_lucide_arrow_up,
                    sizeDp = 16f,
                    tintColor = UiKit.TEXT_PRIMARY,
                    rotationDeg = rotationDeg
                )
            )
            UiKit.attachPressMotion(btn, 0.95f)
            return btn
        }

        // Row 1: Duration chips + Jump toggle
        val headerRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (ms in longArrayOf(300L, 700L, 1500L)) {
            val chip = TextView(context).apply {
                text = "${ms}ms"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(UiKit.dp(context, 8f), UiKit.dp(context, 5f), UiKit.dp(context, 8f), UiKit.dp(context, 5f))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = gap }
                setOnClickListener { stepDurationMs = ms; refreshText() }
            }
            UiKit.attachPressMotion(chip, 0.96f)
            durButtons[ms] = chip
            headerRow.addView(chip)
        }

        btnJumpToggle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setPadding(UiKit.dp(context, 9f), UiKit.dp(context, 5f), UiKit.dp(context, 9f), UiKit.dp(context, 5f))
            setOnClickListener {
                jumpEnabled = !jumpEnabled
                refreshText()
            }
        }
        ivJumpIcon = UiKit.lucideIcon(context, R.drawable.ic_lucide_zap, 13f, UiKit.ACCENT_AMBER)
        tvJumpLabel = TextView(context).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
            setPadding(UiKit.dp(context, 4f), 0, 0, 0)
        }
        btnJumpToggle.addView(ivJumpIcon)
        btnJumpToggle.addView(tvJumpLabel)
        UiKit.attachPressMotion(btnJumpToggle, 0.96f)
        headerRow.addView(btnJumpToggle)
        root.addView(headerRow)

        // Live path preview strip
        tvPath = TextView(context).apply {
            setTextColor(UiKit.TEXT_SECONDARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            typeface = Typeface.MONOSPACE
            background = UiKit.roundedBg(context, UiKit.BG_CANVAS, 6f, UiKit.BORDER_SUBTLE, 1f)
            setPadding(UiKit.dp(context, 7f), UiKit.dp(context, 4f), UiKit.dp(context, 7f), UiKit.dp(context, 4f))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = UiKit.dp(context, 6f)
                bottomMargin = UiKit.dp(context, 6f)
            }
        }
        root.addView(tvPath)

        // 8-way D-Pad + side action pills
        val dRow1 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dRow1.addView(dirButton(315f, "upleft", -1f, -1f))
        dRow1.addView(dirButton(0f, "up", 0f, -1f))
        dRow1.addView(dirButton(45f, "upright", 1f, -1f))
        dRow1.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_undo,
                label = "Undo",
                bgColor = UiKit.BG_INPUT,
                borderColor = UiKit.BORDER_SUBTLE,
                iconTint = UiKit.ACCENT_AMBER,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 10.5f,
                padH = 9f,
                padV = 7f
            ) {
                if (steps.isNotEmpty()) { steps.removeAt(steps.lastIndex); refreshText() }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    UiKit.dp(context, 34f)
                ).apply { leftMargin = gap }
            }
        )
        root.addView(dRow1)

        val dRow2 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dRow2.addView(dirButton(270f, "left", -1f, 0f))
        dRow2.addView(dirButton(180f, "down", 0f, 1f))
        dRow2.addView(dirButton(90f, "right", 1f, 0f))
        dRow2.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_trash,
                label = "Clear",
                bgColor = UiKit.BG_INPUT,
                borderColor = UiKit.BORDER_SUBTLE,
                iconTint = UiKit.ACCENT_CRIMSON,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 10.5f,
                padH = 9f,
                padV = 7f
            ) { steps.clear(); refreshText() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    UiKit.dp(context, 34f)
                ).apply { leftMargin = gap }
            }
        )
        root.addView(dRow2)

        val dRow3 = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dRow3.addView(dirButton(225f, "downleft", -1f, 1f))
        dRow3.addView(dirButton(135f, "downright", 1f, 1f))
        dRow3.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_rotate_ccw,
                label = "Reset+Cam",
                bgColor = UiKit.ACCENT_CYAN_BG,
                borderColor = UiKit.ACCENT_CYAN_BORDER,
                iconTint = UiKit.ACCENT_CYAN,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 10.5f,
                padH = 8f,
                padV = 7f
            ) {
                if (busy) return@iconPill
                busy = true
                steps.clear()
                refreshText()
                executor.execute {
                    try {
                        val (w, h) = screenSizeProvider()
                        MacroRunner.performResetAndCamera(w, h, checkRunning = false) { st ->
                            mainHandler.post { tvPath.text = st }
                        }
                    } finally {
                        busy = false
                        refreshText()
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    UiKit.dp(context, 34f)
                ).apply { leftMargin = gap / 2; rightMargin = gap / 2 }
            }
        )
        dRow3.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_x,
                label = null,
                bgColor = UiKit.ACCENT_CRIMSON_BG,
                borderColor = UiKit.ACCENT_CRIMSON_BORDER,
                iconTint = UiKit.ACCENT_CRIMSON,
                iconSizeDp = 15f,
                padH = 9f,
                padV = 7f
            ) { hide() }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    UiKit.dp(context, 34f),
                    UiKit.dp(context, 34f)
                ).apply { leftMargin = gap / 2 }
            }
        )
        root.addView(dRow3)

        // Bottom save row
        val saveRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = UiKit.dp(context, 6f) }
        }
        saveRow.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_save,
                label = "Save NPC",
                bgColor = UiKit.ACCENT_EMERALD,
                borderColor = Color.TRANSPARENT,
                iconTint = UiKit.TEXT_ON_ACCENT,
                textColor = UiKit.TEXT_ON_ACCENT,
                iconSizeDp = 13f,
                textSizeSp = 10.5f,
                padH = 10f,
                padV = 6f
            ) {
                val encoded = steps.joinToString(", ") { it.toToken() }
                Config.pathToSell = encoded
                Config.save(context)
                onSaved("Saved Sell NPC path (${steps.size} steps)")
                steps.clear()
                refreshText()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    .apply { rightMargin = gap }
            }
        )
        saveRow.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_save,
                label = "Save Spot",
                bgColor = UiKit.ACCENT_CYAN,
                borderColor = Color.TRANSPARENT,
                iconTint = UiKit.TEXT_ON_ACCENT,
                textColor = UiKit.TEXT_ON_ACCENT,
                iconSizeDp = 13f,
                textSizeSp = 10.5f,
                padH = 10f,
                padV = 6f
            ) {
                val encoded = steps.joinToString(", ") { it.toToken() }
                Config.pathToSpot = encoded
                Config.save(context)
                onSaved("Saved Fishing Spot path (${steps.size} steps)")
                steps.clear()
                refreshText()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
        )
        root.addView(saveRow)

        refreshText()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            Config.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = UiKit.dp(context, 10f)
            y = UiKit.dp(context, 10f)
        }
        wm.addView(root, lp)
        UiKit.animateOverlayReveal(root)
        rootView = root
    }

    fun hide() {
        rootView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        rootView = null
        isShowing = false
    }
}
