package com.fishbot

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Draggable overlay markers to place START ("Fish" button), REEL (safe tap spot),
 * T1/T2 (fishing bar ends), JOY, NPC, SELL, X, MENU, RST1, RST2 directly on Roblox.
 */
class CalibrationOverlay(
    private val context: Context,
    private val wm: WindowManager,
    private val screenSizeProvider: () -> Pair<Int, Int>,
    private val onSaved: () -> Unit
) {
    private data class PointSpec(
        val label: String,
        val color: Int,
        val getX: () -> Float,
        val getY: () -> Float,
        val setXY: (Float, Float) -> Unit
    )

    private val views = mutableListOf<View>()
    private val tempCoords = HashMap<String, Pair<Float, Float>>()
    var isShowing = false
        private set

    private val specs = listOf(
        PointSpec("START", 0xD90D9488.toInt(), { Config.startX }, { Config.startY }, { x, y -> Config.startX = x; Config.startY = y }),
        PointSpec("REEL", 0xD90891B2.toInt(), { Config.reelX }, { Config.reelY }, { x, y -> Config.reelX = x; Config.reelY = y }),
        PointSpec("POPX", 0xD9DC2626.toInt(), { Config.popupCloseX }, { Config.popupCloseY }, { x, y -> Config.popupCloseX = x; Config.popupCloseY = y }),
        PointSpec("T1", 0xD9D97706.toInt(), { Config.trackX1 }, { Config.trackY1 }, { x, y -> Config.trackX1 = x; Config.trackY1 = y }),
        PointSpec("T2", 0xD9EA580C.toInt(), { Config.trackX2 }, { Config.trackY2 }, { x, y -> Config.trackX2 = x; Config.trackY2 = y }),
        PointSpec("JOY", 0xD92563EB.toInt(), { Config.joyX }, { Config.joyY }, { x, y -> Config.joyX = x; Config.joyY = y }),
        PointSpec("JUMP", 0xD90284C7.toInt(), { Config.jumpX }, { Config.jumpY }, { x, y -> Config.jumpX = x; Config.jumpY = y }),
        PointSpec("NPC", 0xD97C3AED.toInt(), { Config.interactX }, { Config.interactY }, { x, y -> Config.interactX = x; Config.interactY = y }),
        PointSpec("SELL", 0xD9059669.toInt(), { Config.sellBtnX }, { Config.sellBtnY }, { x, y -> Config.sellBtnX = x; Config.sellBtnY = y }),
        PointSpec("X", 0xD9B91C1C.toInt(), { Config.closeShopX }, { Config.closeShopY }, { x, y -> Config.closeShopX = x; Config.closeShopY = y }),
        PointSpec("MENU", 0xD9475569.toInt(), { Config.menuX }, { Config.menuY }, { x, y -> Config.menuX = x; Config.menuY = y }),
        PointSpec("RST1", 0xD96D28D9.toInt(), { Config.resetBtnX }, { Config.resetBtnY }, { x, y -> Config.resetBtnX = x; Config.resetBtnY = y }),
        PointSpec("RST2", 0xD9BE185D.toInt(), { Config.resetConfirmX }, { Config.resetConfirmY }, { x, y -> Config.resetConfirmX = x; Config.resetConfirmY = y })
    )

    fun show() {
        if (isShowing) return
        isShowing = true
        tempCoords.clear()
        val (w, h) = screenSizeProvider()
        val markerPx = UiKit.dp(context, 44f)

        for (spec in specs) {
            val initX = spec.getX().coerceIn(0.02f, 0.98f)
            val initY = spec.getY().coerceIn(0.02f, 0.98f)
            tempCoords[spec.label] = initX to initY

            val tv = TextView(context).apply {
                text = spec.label
                setTextColor(UiKit.TEXT_PRIMARY)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(spec.color)
                    setStroke(UiKit.dp(context, 1.5f).coerceAtLeast(2), UiKit.TEXT_PRIMARY)
                }
            }

            val lp = WindowManager.LayoutParams(
                markerPx, markerPx,
                Config.overlayWindowType(),
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                if (Build.VERSION.SDK_INT >= 30) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else if (Build.VERSION.SDK_INT >= 28) {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                x = (initX * w - markerPx / 2f).toInt()
                y = (initY * h - markerPx / 2f).toInt()
            }

            var startRawX = 0f; var startRawY = 0f; var startLpX = 0; var startLpY = 0
            var originOffsetX = 0; var originOffsetY = 0
            val loc = IntArray(2)
            tv.setOnTouchListener { _, e ->
                val (cw, ch) = screenSizeProvider()
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> {
                        tv.getLocationOnScreen(loc)
                        originOffsetX = loc[0] - lp.x
                        originOffsetY = loc[1] - lp.y
                        startRawX = e.rawX; startRawY = e.rawY
                        startLpX = lp.x; startLpY = lp.y
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        lp.x = (startLpX + (e.rawX - startRawX)).toInt().coerceIn(-markerPx / 2, cw - markerPx / 2)
                        lp.y = (startLpY + (e.rawY - startRawY)).toInt().coerceIn(-markerPx / 2, ch - markerPx / 2)
                        wm.updateViewLayout(tv, lp)
                        val cx = ((lp.x + originOffsetX + markerPx / 2f) / cw.coerceAtLeast(1)).coerceIn(0.01f, 0.99f)
                        val cy = ((lp.y + originOffsetY + markerPx / 2f) / ch.coerceAtLeast(1)).coerceIn(0.01f, 0.99f)
                        tempCoords[spec.label] = cx to cy
                        true
                    }
                    else -> false
                }
            }
            wm.addView(tv, lp)
            views.add(tv)
        }

        val bar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.roundedBg(context, UiKit.BG_HUD_DEEP, 10f, UiKit.BORDER_HUD, 1f)
            setPadding(UiKit.dp(context, 12f), UiKit.dp(context, 7f), UiKit.dp(context, 9f), UiKit.dp(context, 7f))
            gravity = Gravity.CENTER_VERTICAL
        }
        bar.addView(TextView(context).apply {
            text = "Drag markers to align game targets"
            setTextColor(UiKit.TEXT_PRIMARY)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setPadding(0, 0, UiKit.dp(context, 10f), 0)
        })
        bar.addView(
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
                for (spec in specs) {
                    tempCoords[spec.label]?.let { (nx, ny) -> spec.setXY(nx, ny) }
                }
                Config.save(context)
                hide()
                onSaved()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { rightMargin = UiKit.dp(context, 6f) }
            }
        )
        bar.addView(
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

        val barLp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            Config.overlayWindowType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = UiKit.dp(context, 12f)
        }
        wm.addView(bar, barLp)
        UiKit.animateOverlayReveal(bar)
        views.add(bar)
    }

    fun hide() {
        for (v in views) {
            try { wm.removeView(v) } catch (_: Exception) {}
        }
        views.clear()
        isShowing = false
    }
}
