package com.fishbot

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognizer
import kotlin.math.max
import kotlin.math.min

/**
 * Freezes the game screen so the user can drag a box over the Biome text
 * and immediately test ML Kit OCR before saving.
 */
class BiomeRegionOverlay(
    private val context: Context,
    private val wm: WindowManager,
    private val recognizerProvider: () -> TextRecognizer,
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

        var left = Config.biomeLeft
        var top = Config.biomeTop
        var right = Config.biomeRight
        var bottom = Config.biomeBottom

        var dragStartX = 0f
        var dragStartY = 0f

        val frame = FrameLayout(context)

        val shadePaint = Paint().apply { color = 0x66000000 }
        val boxFillPaint = Paint().apply { color = 0x2610B981 }
        val boxStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = UiKit.ACCENT_EMERALD
            strokeWidth = 5f
            style = Paint.Style.STROKE
        }

        lateinit var tvHint: TextView

        fun testCurrentBox() {
            val bmp = snapshot ?: return
            val x = (left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
            val y = (top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
            val cw = ((right - left) * bmp.width).toInt().coerceIn(1, bmp.width - x)
            val ch = ((bottom - top) * bmp.height).toInt().coerceIn(1, bmp.height - y)
            if (cw < 8 || ch < 8) {
                tvHint.text = "Box too small - drag a rectangle around the Biome name"
                return
            }
            tvHint.text = "Testing OCR inside green box..."
            val crop = Bitmap.createBitmap(bmp, x, y, cw, ch)
            val pre = BiomeMatcher.preprocessForOcr(crop)
            crop.recycle()
            recognizerProvider().process(InputImage.fromBitmap(pre, 0))
                .addOnSuccessListener { result ->
                    pre.recycle()
                    val raw = result.text.replace("\n", " ").trim()
                    val matched = BiomeMatcher.matchBiome(raw, Config.biomes, allowAnyKnown = true)
                    tvHint.text = if (raw.isEmpty()) {
                        "OCR: (no text) - drag box tightly around the Biome text"
                    } else {
                        "OCR: \"$raw\" -> Biome: ${matched?.uppercase() ?: "(no match)"} - Tap Save"
                    }
                }
                .addOnFailureListener {
                    pre.recycle()
                    tvHint.text = "OCR test failed"
                }
        }

        val canvasView = object : View(context) {
            override fun onDraw(canvas: Canvas) {
                val bmp = snapshot ?: return
                canvas.drawBitmap(bmp, null, Rect(0, 0, width, height), null)
                canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), shadePaint)
                val rf = RectF(left * width, top * height, right * width, bottom * height)
                canvas.drawRect(rf, boxFillPaint)
                canvas.drawRect(rf, boxStrokePaint)
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                val nx = (event.x / width.coerceAtLeast(1)).coerceIn(0f, 1f)
                val ny = (event.y / height.coerceAtLeast(1)).coerceIn(0f, 1f)
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = nx; dragStartY = ny
                        left = nx; right = nx; top = ny; bottom = ny
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        left = min(dragStartX, nx); right = max(dragStartX, nx)
                        top = min(dragStartY, ny); bottom = max(dragStartY, ny)
                        invalidate()
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        left = min(dragStartX, nx); right = max(dragStartX, nx)
                        top = min(dragStartY, ny); bottom = max(dragStartY, ny)
                        invalidate()
                        testCurrentBox()
                        return true
                    }
                }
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
            text = "Drag a green box tightly around the Biome text"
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
                iconRes = R.drawable.ic_lucide_compass,
                label = "Test",
                bgColor = UiKit.BG_INPUT,
                borderColor = UiKit.BORDER_SUBTLE,
                iconTint = UiKit.ACCENT_CYAN,
                textColor = UiKit.TEXT_PRIMARY,
                iconSizeDp = 13f,
                textSizeSp = 11f,
                padH = 9f,
                padV = 6f
            ) { testCurrentBox() }.apply {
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
                if (right - left < 0.02f || bottom - top < 0.02f) {
                    tvHint.text = "Box too small - please drag again"
                    return@iconPill
                }
                Config.biomeLeft = left
                Config.biomeRight = right
                Config.biomeTop = top
                Config.biomeBottom = bottom
                Config.save(context)
                hide()
                onSaved("Saved Biome OCR region")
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

        testCurrentBox()
    }

    fun hide() {
        rootView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        rootView = null
        snapshot?.let { if (!it.isRecycled) it.recycle() }
        snapshot = null
        isShowing = false
    }
}
