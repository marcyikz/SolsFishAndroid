package com.fishbot

import android.content.Context
import android.graphics.Color
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView

/**
 * Shared "Abyssal Telemetry / Deep-Sea Tacklebox" design tokens, Lucide icon controls,
 * and subtle reduced-motion-aware feedback helpers.
 */
object UiKit {
    // Palette
    const val BG_CANVAS = 0xFF0A0E17.toInt()
    const val BG_HEADER = 0xFF0D1320.toInt()
    const val BG_CARD = 0xFF121826.toInt()
    const val BG_INPUT = 0xFF1A2336.toInt()
    const val BG_INPUT_FOCUS = 0xFF1E293E.toInt()
    const val BG_HUD = 0xE80F172A.toInt()
    const val BG_HUD_DEEP = 0xF00A0F1D.toInt()

    const val BORDER_SUBTLE = 0xFF263248.toInt()
    const val BORDER_HUD = 0x5522D3EE.toInt()

    const val ACCENT_CYAN = 0xFF22D3EE.toInt()
    const val ACCENT_CYAN_BG = 0x2222D3EE.toInt()
    const val ACCENT_CYAN_BORDER = 0x6622D3EE.toInt()

    const val ACCENT_EMERALD = 0xFF10B981.toInt()
    const val ACCENT_EMERALD_BG = 0x2410B981.toInt()
    const val ACCENT_EMERALD_BORDER = 0x6610B981.toInt()

    const val ACCENT_CRIMSON = 0xFFEF4444.toInt()
    const val ACCENT_CRIMSON_SOLID = 0xFFDC2626.toInt()
    const val ACCENT_CRIMSON_BG = 0x29EF4444.toInt()
    const val ACCENT_CRIMSON_BORDER = 0x66EF4444.toInt()

    const val ACCENT_AMBER = 0xFFF59E0B.toInt()
    const val ACCENT_AMBER_BG = 0x24F59E0B.toInt()
    const val ACCENT_AMBER_BORDER = 0x66F59E0B.toInt()

    const val TEXT_PRIMARY = 0xFFF1F5F9.toInt()
    const val TEXT_SECONDARY = 0xFF94A3B8.toInt()
    const val TEXT_MUTED = 0xFF64748B.toInt()
    const val TEXT_ON_ACCENT = 0xFF06101B.toInt()

    private val easeOut = DecelerateInterpolator(1.6f)

    fun dp(ctx: Context, v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics).toInt()

    fun dpf(ctx: Context, v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, ctx.resources.displayMetrics)

    fun isReducedMotion(ctx: Context): Boolean = try {
        Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    } catch (_: Throwable) {
        false
    }

    fun roundedBg(
        ctx: Context,
        fillColor: Int,
        radiusDp: Float = 12f,
        strokeColor: Int = Color.TRANSPARENT,
        strokeWidthDp: Float = 0f
    ): GradientDrawable = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fillColor)
        cornerRadius = dpf(ctx, radiusDp)
        if (strokeWidthDp > 0f && strokeColor != Color.TRANSPARENT) {
            setStroke(dp(ctx, strokeWidthDp).coerceAtLeast(1), strokeColor)
        }
    }

    fun dotDrawable(ctx: Context, color: Int, sizeDp: Float = 8f): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(color)
            val px = dp(ctx, sizeDp)
            setSize(px, px)
        }

    /**
     * Attaches snappy press-scale feedback (0.97f for buttons, 0.985f for cards) without
     * intercepting clicks. Respects system reduced motion by falling back to a brief alpha dip.
     */
    fun attachPressMotion(view: View, pressedScale: Float = 0.97f) {
        view.setOnTouchListener { v, event ->
            val reduced = isReducedMotion(v.context)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.animate().cancel()
                    if (reduced) {
                        v.alpha = 0.82f
                    } else {
                        v.animate()
                            .scaleX(pressedScale)
                            .scaleY(pressedScale)
                            .setDuration(80L)
                            .setInterpolator(easeOut)
                            .start()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().cancel()
                    if (reduced) {
                        v.alpha = 1f
                    } else {
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(140L)
                            .setInterpolator(easeOut)
                            .start()
                    }
                }
            }
            false
        }
    }

    /** Crisp ease-out entrance for cards and floating overlays (fade-only under reduced motion). */
    fun animateEntrance(view: View, delayMs: Long = 0L, translateDp: Float = 8f, durationMs: Long = 200L) {
        val reduced = isReducedMotion(view.context)
        view.alpha = 0f
        view.translationY = if (reduced) 0f else dpf(view.context, translateDp)
        view.animate()
            .alpha(1f)
            .translationY(0f)
            .setStartDelay(if (reduced) 0L else delayMs)
            .setDuration(if (reduced) 120L else durationMs)
            .setInterpolator(easeOut)
            .start()
    }

    /** Quick subtle popup reveal for floating HUD / overlays. */
    fun animateOverlayReveal(view: View) {
        val reduced = isReducedMotion(view.context)
        view.alpha = 0f
        if (!reduced) {
            view.scaleX = 0.95f
            view.scaleY = 0.95f
        }
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(if (reduced) 100L else 150L)
            .setInterpolator(easeOut)
            .start()
    }

    fun lucideIcon(
        ctx: Context,
        resId: Int,
        sizeDp: Float = 16f,
        tintColor: Int = TEXT_PRIMARY,
        rotationDeg: Float = 0f
    ): ImageView = ImageView(ctx).apply {
        setImageResource(resId)
        setColorFilter(tintColor, PorterDuff.Mode.SRC_IN)
        scaleType = ImageView.ScaleType.FIT_CENTER
        rotation = rotationDeg
        val px = dp(ctx, sizeDp)
        layoutParams = LinearLayout.LayoutParams(px, px)
    }

    /** Compact Lucide icon + optional label pill used across HUD, overlays, and action bars. */
    fun iconPill(
        ctx: Context,
        iconRes: Int,
        label: String? = null,
        bgColor: Int = BG_INPUT,
        borderColor: Int = BORDER_SUBTLE,
        iconTint: Int = TEXT_PRIMARY,
        textColor: Int = TEXT_PRIMARY,
        iconSizeDp: Float = 14f,
        textSizeSp: Float = 11f,
        padH: Float = 9f,
        padV: Float = 6f,
        radiusDp: Float = 8f,
        bold: Boolean = true,
        pressedScale: Float = 0.96f,
        onClick: () -> Unit
    ): LinearLayout {
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            background = roundedBg(ctx, bgColor, radiusDp, borderColor, if (borderColor != Color.TRANSPARENT) 1f else 0f)
            setPadding(dp(ctx, padH), dp(ctx, padV), dp(ctx, padH), dp(ctx, padV))
            setOnClickListener { onClick() }
        }
        val iv = lucideIcon(ctx, iconRes, iconSizeDp, iconTint)
        container.addView(iv)
        if (!label.isNullOrEmpty()) {
            val tv = TextView(ctx).apply {
                text = label
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, textSizeSp)
                if (bold) typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
                setPadding(dp(ctx, 5f), 0, 0, 0)
                maxLines = 1
            }
            container.addView(tv)
        }
        attachPressMotion(container, pressedScale)
        return container
    }

    /** Applies consistent dark-theme cyan track + crisp thumb drawables to a framework Switch. */
    fun styleSwitch(ctx: Context, sw: Switch) {
        sw.showText = false
        sw.text = ""
        val trackW = dp(ctx, 44f)
        val trackH = dp(ctx, 24f)
        val thumbSize = dp(ctx, 18f)
        val inset = dp(ctx, 3f)

        val trackOn = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(ACCENT_CYAN)
            setSize(trackW, trackH)
        }
        val trackOff = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = trackH / 2f
            setColor(0xFF233046.toInt())
            setStroke(dp(ctx, 1f).coerceAtLeast(1), BORDER_SUBTLE)
            setSize(trackW, trackH)
        }
        val trackStates = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_checked), trackOn)
            addState(intArrayOf(), trackOff)
        }

        val thumbCircle = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(TEXT_PRIMARY)
            setSize(thumbSize, thumbSize)
        }
        val thumbLayer = LayerDrawable(arrayOf(thumbCircle)).apply {
            setLayerInset(0, inset, inset, inset, inset)
        }

        sw.trackDrawable = trackStates
        sw.thumbDrawable = thumbLayer
    }

    fun divider(ctx: Context, verticalMarginDp: Float = 10f): View = View(ctx).apply {
        setBackgroundColor(BORDER_SUBTLE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            dp(ctx, 1f).coerceAtLeast(1)
        ).apply {
            topMargin = dp(ctx, verticalMarginDp)
            bottomMargin = dp(ctx, verticalMarginDp)
        }
    }
}
