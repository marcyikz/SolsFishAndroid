package com.fishbot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Freezes the current game screen so the user can tap the exact left & right ends
 * of the fishing bar (T1 -> T2). Target block color is auto-detected for ANY color.
 */
class BarPickerOverlay(
    private val context: Context,
    private val wm: WindowManager,
    private val onSaved: (String) -> Unit
) {
    private var rootView: View? = null
    private var snapshot: Bitmap? = null
    var isShowing = false
        private set

    fun show(bitmap: Bitmap) {
        hide()
        isShowing = true
        snapshot = bitmap

        var step = 0
        var t1Pt: Pair<Float, Float>? = Config.trackX1 to Config.trackY1
        var t2Pt: Pair<Float, Float>? = Config.trackX2 to Config.trackY2

        val frame = FrameLayout(context)

        val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = UiKit.ACCENT_AMBER
            strokeWidth = 6f
            style = Paint.Style.STROKE
        }
        val paintPointerBand = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x8822D3EE.toInt()
            strokeWidth = 3f
            style = Paint.Style.STROKE
        }
        val paintCircle = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        val paintStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            strokeWidth = 4f
            style = Paint.Style.STROKE
        }
        val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            isFakeBoldText = true
        }

        lateinit var tvHint: TextView

        fun updateHint() {
            tvHint.text = when (step) {
                0 -> "Step 1/2: Tap LEFT end of the UPPER THICK fishing bar (not bottom thin progress bar)"
                1 -> "Step 2/2: Tap RIGHT end of the UPPER THICK fishing bar"
                else -> "Track set. Cyan box should frame the white pointer arrow -> Tap Save"
            }
        }

        val canvasView = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                val bmp = snapshot ?: return
                canvas.drawBitmap(bmp, null, Rect(0, 0, width, height), null)
                if (t1Pt != null && t2Pt != null) {
                    val x1 = t1Pt!!.first * width
                    val x2 = t2Pt!!.first * width
                    val yMid = ((t1Pt!!.second + t2Pt!!.second) / 2f) * height
                    canvas.drawLine(x1, yMid, x2, yMid, paintLine)
                    // Preview pointer scan zone above track
                    val pTop = yMid - 0.068f * height
                    val pBot = yMid - 0.028f * height
                    canvas.drawRect(minOf(x1, x2), pTop, maxOf(x1, x2), pBot, paintPointerBand)
                }
                t1Pt?.let { (x, y) ->
                    paintCircle.color = UiKit.ACCENT_CYAN
                    canvas.drawCircle(x * width, y * height, 14f, paintCircle)
                    canvas.drawCircle(x * width, y * height, 14f, paintStroke)
                    canvas.drawText("T1", x * width + 18f, y * height + 10f, paintText)
                }
                t2Pt?.let { (x, y) ->
                    paintCircle.color = UiKit.ACCENT_AMBER
                    canvas.drawCircle(x * width, y * height, 14f, paintCircle)
                    canvas.drawCircle(x * width, y * height, 14f, paintStroke)
                    canvas.drawText("T2", x * width + 18f, y * height + 10f, paintText)
                }
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.action != MotionEvent.ACTION_DOWN) return true
                val nx = (event.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                val ny = (event.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                when (step) {
                    0 -> { t1Pt = nx to ny; t2Pt = null; step = 1 }
                    1 -> { t2Pt = nx to ny; step = 2 }
                    else -> { t1Pt = nx to ny; t2Pt = null; step = 1 }
                }
                updateHint()
                invalidate()
                return true
            }
        }
        frame.addView(
            canvasView,
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT)
        )

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.roundedBg(context, UiKit.BG_HUD_DEEP, 10f, UiKit.BORDER_HUD, 1f)
            setPadding(UiKit.dp(context, 12f), UiKit.dp(context, 8f), UiKit.dp(context, 10f), UiKit.dp(context, 8f))
            gravity = Gravity.CENTER_VERTICAL
        }
        tvHint = TextView(context).apply {
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, 0, UiKit.dp(context, 8f), 0)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(tvHint)

        val btnGap = UiKit.dp(context, 6f)
        topBar.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_rotate_ccw,
                label = "Reset",
                bgColor = UiKit.BG_INPUT,
                borderColor = UiKit.BORDER_SUBTLE,
                iconTint = UiKit.ACCENT_AMBER,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 11f,
                padH = 9f,
                padV = 6f
            ) {
                step = 0
                t1Pt = null; t2Pt = null
                updateHint()
                canvasView.invalidate()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = btnGap }
            }
        )

        topBar.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_save,
                label = "Save",
                bgColor = UiKit.ACCENT_EMERALD,
                borderColor = Color.TRANSPARENT,
                iconTint = UiKit.TEXT_ON_ACCENT,
                textColor = UiKit.TEXT_ON_ACCENT,
                iconSizeDp = 13f,
                textSizeSp = 11f,
                padH = 10f,
                padV = 6f
            ) {
                if (t1Pt != null && t2Pt != null) {
                    val yAvg = (t1Pt!!.second + t2Pt!!.second) / 2f
                    Config.trackX1 = minOf(t1Pt!!.first, t2Pt!!.first)
                    Config.trackX2 = maxOf(t1Pt!!.first, t2Pt!!.first)
                    Config.trackY1 = yAvg
                    Config.trackY2 = yAvg
                    Config.save(context)
                    hide()
                    onSaved("Saved fishing track bounds (any target color supported)")
                } else {
                    tvHint.text = "Please tap both LEFT and RIGHT ends of the fishing bar"
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = btnGap }
            }
        )

        topBar.addView(
            UiKit.iconPill(
                ctx = context,
                iconRes = R.drawable.ic_lucide_x,
                label = "Cancel",
                bgColor = UiKit.ACCENT_CRIMSON_BG,
                borderColor = UiKit.ACCENT_CRIMSON_BORDER,
                iconTint = UiKit.ACCENT_CRIMSON,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 11f,
                padH = 9f,
                padV = 6f
            ) { hide() }
        )

        val topBarLp = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP
        ).apply {
            val m = UiKit.dp(context, 10f)
            setMargins(m, m, m, 0)
        }
        frame.addView(topBar, topBarLp)

        updateHint()

        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            Config.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.OPAQUE
        ).apply {
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        wm.addView(frame, lp)
        rootView = frame
    }

    fun hide() {
        rootView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        rootView = null
        snapshot?.let { if (!it.isRecycled) it.recycle() }
        snapshot = null
        isShowing = false
    }
}
